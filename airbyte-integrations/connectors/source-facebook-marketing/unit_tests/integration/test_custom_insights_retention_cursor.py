#
# Copyright (c) 2026 Airbyte, Inc., all rights reserved.
#

"""End-to-end read of a custom insights stream whose start date predates Facebook's retention window.

Regression test for https://github.com/airbytehq/oncall/issues/14027: the cursor (`date_start`) was never
written for such streams, so every sync re-read the whole ~37-month window. The test runs the real
`read` entrypoint twice, carrying state from the first sync into the second, with Facebook answered by
callbacks that respond to whichever report jobs the connector asks for.
"""

import json
import re
from datetime import date, datetime, timedelta
from typing import Any, List, Mapping
from urllib.parse import parse_qs

import freezegun
import requests_mock as requests_mock_lib
from source_facebook_marketing.streams.async_job import Status

from airbyte_cdk.models import AirbyteStateMessage, SyncMode

from .config import ACCOUNT_ID
from .request_builder import API_VERSION
from .utils import config, read_output


_INSIGHT_NAME = "retention_insights"
# The connector names custom insight streams "Custom" + name, converted to snake case.
_STREAM_NAME = f"custom{_INSIGHT_NAME}"
_TODAY = date(2026, 4, 3)
# 1122 days before _TODAY: the earliest date the connector requests from Facebook.
_RETENTION_DATE = date(2023, 3, 8)
_CUSTOM_END_DATE = date(2023, 3, 30)
_GRAPH = f"https://graph.facebook.com/{API_VERSION}"
_FIELDS = ["account_id", "impressions"]


class _FakeInsightsApi:
    """Answers the async insights flow for any date range: start job, poll status, download results."""

    def __init__(self, mocker: requests_mock_lib.Mocker) -> None:
        self.job_start_dates: List[str] = []
        self.job_requests: List[Mapping[str, Any]] = []
        mocker.get(re.compile(rf"{re.escape(_GRAPH)}/act_{ACCOUNT_ID}/?\?"), json=self._account)
        mocker.get(re.compile(rf"{re.escape(_GRAPH)}/act_{ACCOUNT_ID}/insights\?"), json={}, headers=self._throttle_headers())
        mocker.post(re.compile(rf"{re.escape(_GRAPH)}/act_{ACCOUNT_ID}/insights"), json=self._start_job)
        mocker.post(re.compile(rf"{re.escape(_GRAPH)}/?(\?|$)"), json=self._job_status_batch)
        mocker.get(re.compile(rf"{re.escape(_GRAPH)}/job_\d{{8}}/insights"), json=self._job_results)

    @staticmethod
    def _account(request: Any, context: Any) -> Mapping[str, Any]:
        return {"account_id": ACCOUNT_ID, "id": f"act_{ACCOUNT_ID}", "timezone_name": "Etc/UTC"}

    @staticmethod
    def _throttle_headers() -> Mapping[str, str]:
        throttle = {"app_id_util_pct": 0, "acc_id_util_pct": 0, "ads_api_access_tier": "standard_access"}
        return {"x-fb-ads-insights-throttle": json.dumps(throttle)}

    def _start_job(self, request: Any, context: Any) -> Mapping[str, Any]:
        body = parse_qs(request.text)
        time_range = json.loads(body["time_range"][0])
        since = time_range["since"]
        self.job_start_dates.append(since)
        self.job_requests.append(
            {
                "since": since,
                "until": time_range["until"],
                "level": body["level"][0],
                "time_increment": body["time_increment"][0],
                "fields": json.loads(body["fields"][0]),
            }
        )
        return {"report_run_id": f"job_{since.replace('-', '')}"}

    @staticmethod
    def _job_status_batch(request: Any, context: Any) -> List[Mapping[str, Any]]:
        batch = json.loads(parse_qs(request.text)["batch"][0])
        job_ids = [item["relative_url"].strip("/").split("?")[0] for item in batch]
        return [
            {
                "code": 200,
                "body": json.dumps(
                    {"id": job_id, "account_id": ACCOUNT_ID, "async_status": Status.COMPLETED.value, "async_percent_completion": 100}
                ),
            }
            for job_id in job_ids
        ]

    @staticmethod
    def _job_results(request: Any, context: Any) -> Mapping[str, Any]:
        day = re.search(r"job_(\d{8})/insights", request.url).group(1)
        day = f"{day[:4]}-{day[4:6]}-{day[6:]}"
        return {"data": [{"account_id": ACCOUNT_ID, "date_start": day, "date_stop": day, "impressions": "1"}]}


def _custom_insights_config() -> Any:
    return (
        config()
        .with_start_date(datetime(2026, 1, 1))
        .with_end_date(datetime(2026, 4, 2))
        .with_custom_insights(
            [
                {
                    "name": _INSIGHT_NAME,
                    "level": "account",
                    "fields": _FIELDS,
                    "time_increment": 1,
                    "start_date": "2022-01-01T00:00:00Z",
                    "end_date": f"{_CUSTOM_END_DATE.isoformat()}T00:00:00Z",
                    "insights_lookback_window": 1,
                }
            ]
        )
    )


def _assert_daily_account_jobs(job_requests: List[Mapping[str, Any]]) -> None:
    """Every job is a one-day account-level report with the configured fields, not just the right start date."""
    for job in job_requests:
        assert job["until"] == job["since"], job
        assert job["level"] == "account", job
        assert job["time_increment"] == "1", job
        assert job["fields"] == _FIELDS, job


def _account_state(state_message: AirbyteStateMessage) -> Mapping[str, Any]:
    stream_state = state_message.state.stream.stream_state.__dict__
    return stream_state.get(ACCOUNT_ID, {})


@freezegun.freeze_time(f"{_TODAY.isoformat()}T12:00:00Z")
def test_custom_insights_start_before_retention_writes_cursor_and_next_sync_reads_only_lookback() -> None:
    all_days = [(_RETENTION_DATE + timedelta(days=offset)).isoformat() for offset in range((_CUSTOM_END_DATE - _RETENTION_DATE).days + 1)]

    with requests_mock_lib.Mocker() as mocker:
        api = _FakeInsightsApi(mocker)
        first = read_output(config_builder=_custom_insights_config(), stream_name=_STREAM_NAME, sync_mode=SyncMode.incremental)

    assert not first.errors, first.errors
    assert sorted(api.job_start_dates) == all_days
    _assert_daily_account_jobs(api.job_requests)
    assert len(first.records) == len(all_days)
    first_state = _account_state(first.state_messages[-1])
    assert first_state.get("date_start") == _CUSTOM_END_DATE.isoformat(), f"cursor not written; state={first_state}"
    assert first_state.get("slices") == []

    with requests_mock_lib.Mocker() as mocker:
        api = _FakeInsightsApi(mocker)
        second = read_output(
            config_builder=_custom_insights_config(),
            stream_name=_STREAM_NAME,
            sync_mode=SyncMode.incremental,
            state=[first.state_messages[-1].state],
        )

    assert not second.errors, second.errors
    # Cursor 2023-03-30 minus the 1-day lookback window: only two daily jobs, not the full window again.
    assert sorted(api.job_start_dates) == [(_CUSTOM_END_DATE - timedelta(days=1)).isoformat(), _CUSTOM_END_DATE.isoformat()]
    _assert_daily_account_jobs(api.job_requests)
    assert _account_state(second.state_messages[-1]).get("date_start") == _CUSTOM_END_DATE.isoformat()
