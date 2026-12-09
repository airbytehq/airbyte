# Copyright (c) 2026 Airbyte, Inc., all rights reserved.

"""Behaviour tests for manifest.yaml (Zernio API v2) against mocked responses.

Response shapes and error bodies are the ones the Zernio API v2 returned to a
live team account. These tests pin paging, partitioning and error handling.
(requests_mock lower-cases query-string values in .qs.)
"""

from datetime import datetime, timezone
from pathlib import Path

import yaml

from airbyte_cdk.models import SyncMode
from airbyte_cdk.sources.declarative.concurrent_declarative_source import ConcurrentDeclarativeSource
from airbyte_cdk.test.catalog_builder import CatalogBuilder, ConfiguredAirbyteStreamBuilder
from airbyte_cdk.test.entrypoint_wrapper import read


MANIFEST_TEXT = (Path(__file__).parents[1] / "manifest.yaml").read_text()
MANIFEST = yaml.safe_load(MANIFEST_TEXT)
API = "https://api.zernio.com/v2"
CONFIG = {"api_key": "zk-test", "start_date": "2025-03-15"}
ACCOUNTS = [
    {"id": "fb1", "platform": "facebook", "profileId": "p1"},
    {"id": "ig1", "platform": "instagram", "profileId": "p1"},
    {"id": "yt1", "platform": "youtube", "profileId": "p1"},
]
DONE = {"nextCursor": None, "hasMore": False}


def _read(stream, config=CONFIG, expecting_exception=False, mode=SyncMode.full_refresh, state=None):
    catalog = CatalogBuilder().with_stream(ConfiguredAirbyteStreamBuilder().with_name(stream).with_sync_mode(mode)).build()
    source = ConcurrentDeclarativeSource(source_config=MANIFEST, config=config, catalog=catalog, state=state)
    return read(source, config, catalog, state=state, expecting_exception=expecting_exception)


def _records(output):
    return [r.record.data for r in output.records]


def _sent(requests_mock, path):
    return [r for r in requests_mock.request_history if r.url.split("?")[0] == f"{API}{path}"]


def _mock_accounts(requests_mock, accounts=ACCOUNTS):
    requests_mock.get(f"{API}/accounts", json={"data": accounts, "pagination": DONE})


def _error(status, code, type_, **details):
    return {"status_code": status, "json": {"error": {"code": code, "type": type_, "message": code, "details": details or None}}}


def test_manifest_has_no_duplicate_keys():
    class Strict(yaml.SafeLoader):
        pass

    def mapping(loader, node, deep=False):
        keys = [loader.construct_object(k, deep=deep) for k, _ in node.value]
        assert len(keys) == len(set(keys)), sorted(k for k in keys if keys.count(k) > 1)
        return yaml.SafeLoader.construct_mapping(loader, node, deep)

    Strict.add_constructor(yaml.resolver.BaseResolver.DEFAULT_MAPPING_TAG, mapping)
    yaml.load(MANIFEST_TEXT, Loader=Strict)


def test_accounts_cursor_paging_until_has_more_is_false(requests_mock):
    requests_mock.get(
        f"{API}/accounts",
        [
            {"json": {"data": [ACCOUNTS[0]], "pagination": {"nextCursor": "c2", "hasMore": True}}},
            {"json": {"data": [ACCOUNTS[1]], "pagination": DONE}},
        ],
    )
    output = _read("accounts")

    assert [r["id"] for r in _records(output)] == ["fb1", "ig1"]
    calls = _sent(requests_mock, "/accounts")
    assert calls[0].headers["Authorization"] == "Bearer zk-test"
    assert calls[0].qs["includeoverlimit"] == ["true"] and calls[0].qs["limit"] == ["100"]
    assert "cursor" not in calls[0].qs and calls[1].qs["cursor"] == ["c2"] and calls[1].qs["limit"] == ["100"]


def test_bad_api_key_fails_the_sync_as_config_error(requests_mock):
    requests_mock.get(f"{API}/profiles", **_error(401, "invalid_credentials", "authentication_error"))
    output = _read("profiles", expecting_exception=True)

    assert not _records(output)
    assert output.errors and output.errors[-1].trace.error.failure_type.value == "config_error"


def test_team_wide_400_fails_the_sync(requests_mock):
    requests_mock.get(f"{API}/posts", **_error(400, "unknown_field", "invalid_request_error"))
    output = _read("posts", expecting_exception=True)
    assert output.errors


def test_external_posts_per_account_and_bad_account_skipped(requests_mock):
    _mock_accounts(requests_mock)
    for acc in ("fb1", "ig1"):
        requests_mock.get(f"{API}/accounts/{acc}/external-posts", json={"data": [{"id": f"x-{acc}"}], "pagination": DONE})
    requests_mock.get(f"{API}/accounts/yt1/external-posts", **_error(401, "token_expired", "platform_error"))
    output = _read("external_posts")

    assert sorted((r["id"], r["account_id"]) for r in _records(output)) == [("x-fb1", "fb1"), ("x-ig1", "ig1")]
    assert not output.errors


def test_post_analytics_year_windows_cursor_paging_and_post_id(requests_mock):
    _mock_accounts(requests_mock, [ACCOUNTS[0]])

    def metrics(request, context):
        if request.qs["fromdate"] != ["2025-03-15"]:
            return {"data": [], "pagination": DONE}
        if "cursor" not in request.qs:
            return {
                "data": [{"externalPostId": f"e{i}", "postId": None} for i in range(100)],
                "pagination": {"nextCursor": "n2", "hasMore": True},
            }
        return {"data": [{"externalPostId": None, "postId": "z1"}], "pagination": DONE}

    requests_mock.get(f"{API}/metrics/posts", json=metrics)
    output = _read("post_analytics")

    records = _records(output)
    assert len(records) == 101 and {r["account_id"] for r in records} == {"fb1"}
    assert records[0]["post_id"] == "e0" and records[-1]["post_id"] == "z1"
    calls = _sent(requests_mock, "/metrics/posts")
    assert {c.qs["include"][0] for c in calls} == {"post"}
    windows = sorted({(c.qs["fromdate"][0], c.qs["todate"][0]) for c in calls})
    this_year = datetime.now(timezone.utc).year
    assert windows[0] == ("2025-03-15", "2025-12-31")
    assert len(windows) == this_year - 2025 + 1
    assert windows[-1][1] == datetime.now(timezone.utc).strftime("%Y-%m-%d")


def test_post_timeline_first_sync_from_start_date_then_last_day_minus_7(requests_mock):
    _mock_accounts(requests_mock, [ACCOUNTS[0]])

    def metrics(request, context):
        if "postid" in request.qs:
            days = [{"date": d, "platform": "facebook", "metrics": {"views": 1}} for d in ("2026-11-09", "2026-11-12")]
            in_slice = [r for r in days if request.qs["fromdate"][0] <= r["date"] <= request.qs["todate"][0]]
            return {"data": in_slice, "pagination": DONE}
        if request.qs["fromdate"] == ["2025-03-15"]:
            return {"data": [{"externalPostId": "p1"}, {"postId": "p2"}], "pagination": DONE}
        return {"data": [], "pagination": DONE}

    requests_mock.get(f"{API}/metrics/posts", json=metrics)
    first = _read("post_timeline", mode=SyncMode.incremental)

    assert len(_records(first)) == 4 and {r["post_id"] for r in _records(first)} == {"p1", "p2"}
    assert {r["account_id"] for r in _records(first)} == {"fb1"}
    calls = [c for c in _sent(requests_mock, "/metrics/posts") if "postid" in c.qs]
    assert {c.qs["postid"][0] for c in calls} == {"p1", "p2"}
    assert {c.qs["granularity"][0] for c in calls} == {"day"}
    assert min(c.qs["fromdate"][0] for c in calls) == "2025-03-15"
    # 365-day slices: /metrics/posts refuses more than 366 days
    assert all((datetime.fromisoformat(c.qs["todate"][0]) - datetime.fromisoformat(c.qs["fromdate"][0])).days < 366 for c in calls)
    assert "2026-11-12" in str(first.state_messages[-1].state.stream.stream_state.__dict__)

    requests_mock.reset_mock()
    second = _read("post_timeline", mode=SyncMode.incremental, state=[first.state_messages[-1].state])

    calls = [c for c in _sent(requests_mock, "/metrics/posts") if "postid" in c.qs]
    assert sorted(c.qs["postid"][0] for c in calls) == ["p1", "p2"]
    # last day landed minus 7 (the CDK may take a further day for the sync's own duration)
    (from_date,) = {c.qs["fromdate"][0] for c in calls}
    assert "2026-11-03" <= from_date <= "2026-11-05"
    assert len(_records(second)) == 4


def test_follower_stats_one_row_per_account_and_day(requests_mock):
    _mock_accounts(requests_mock, [ACCOUNTS[1]])
    requests_mock.get(
        f"{API}/metrics/accounts",
        json={
            "data": [
                {"date": "2026-11-01", "accountId": "ig1", "metrics": {"followers": 5}},
                {"date": "2026-11-02", "accountId": "ig1", "metrics": {"followers": 6}},
            ],
            "pagination": DONE,
        },
    )
    output = _read("follower_stats")

    assert {(r["account_id"], r["date"], r["metrics"]["followers"]) for r in _records(output)} == {
        ("ig1", "2026-11-01", 5),
        ("ig1", "2026-11-02", 6),
    }
    (call,) = _sent(requests_mock, "/metrics/accounts")
    assert call.qs["accountid"] == ["ig1"] and call.qs["metrics"] == ["followers"] and call.qs["granularity"] == ["day"]


def test_insights_only_ask_the_matching_platform(requests_mock):
    _mock_accounts(requests_mock)
    requests_mock.get(
        f"{API}/metrics/insights", json={"data": [{"date": "2026-11-01", "metrics": {"page_follows": 1}}], "pagination": DONE}
    )
    output = _read("facebook_page_insights")

    assert [(r["account_id"], r["date"]) for r in _records(output)] == [("fb1", "2026-11-01")]
    (call,) = _sent(requests_mock, "/metrics/insights")
    assert call.qs["accountid"] == ["fb1"] and call.qs["granularity"] == ["day"] and "page_media_view" in call.qs["metrics"][0]


def test_youtube_quota_429_is_skipped_without_retrying(requests_mock):
    _mock_accounts(requests_mock)
    requests_mock.get(
        f"{API}/metrics/insights", **_error(429, "rate_limited", "rate_limit_error", quotaExhausted=True, quotaScope="DEVELOPER")
    )
    output = _read("youtube_channel_insights")

    assert not _records(output) and not output.errors
    assert len(_sent(requests_mock, "/metrics/insights")) == 1


def test_youtube_quota_503_is_skipped_without_waiting_for_retry_after(requests_mock):
    # The quota answer: 503 with Retry-After until midnight PT (formerly 429 with quotaExhausted).
    _mock_accounts(requests_mock)
    message = "YouTube Analytics daily quota exhausted. Analytics requests succeed again after midnight Pacific Time."
    requests_mock.get(
        f"{API}/metrics/insights",
        status_code=503,
        headers={"Retry-After": "37730"},
        json={"error": {"code": "temporarily_unavailable", "type": "api_error", "message": message, "retryable": True}},
    )
    output = _read("youtube_channel_insights")

    assert not _records(output) and not output.errors
    assert len(_sent(requests_mock, "/metrics/insights")) == 1


def test_long_retry_after_stops_the_stream_instead_of_sleeping(requests_mock):
    requests_mock.get(
        f"{API}/accounts",
        status_code=503,
        headers={"Retry-After": "37730"},
        json={"error": {"code": "temporarily_unavailable", "type": "api_error", "message": "busy"}},
    )
    output = _read("accounts", expecting_exception=True)

    assert not _records(output) and output.errors
    assert len(_sent(requests_mock, "/accounts")) == 1


def test_demographics_metric_per_platform_and_too_few_followers_skipped(requests_mock):
    _mock_accounts(requests_mock)

    def insights(request, context):
        if request.qs["accountid"] == ["ig1"]:
            context.status_code = 400
            return {
                "error": {
                    "code": "invalid_resource_state",
                    "type": "invalid_request_error",
                    "message": "Demographic insights require at least 100 followers.",
                }
            }
        return {"data": [{"date": "2026-12-08", "breakdown": "country", "dimension": "US", "metrics": {"x": 1}}], "pagination": DONE}

    requests_mock.get(f"{API}/metrics/insights", json=insights)
    output = _read("audience_demographics")

    assert sorted((r["account_id"], r["platform"]) for r in _records(output)) == [("fb1", "facebook"), ("yt1", "youtube")]
    assert not output.errors
    metric = {c.qs["accountid"][0]: c.qs["metrics"][0] for c in _sent(requests_mock, "/metrics/insights")}
    assert metric == {"fb1": "follower_demographics", "ig1": "follower_demographics", "yt1": "viewer_demographics"}


def test_comments_only_for_posts_with_comments(requests_mock):
    _mock_accounts(requests_mock, [ACCOUNTS[1]])
    requests_mock.get(
        f"{API}/comments/posts",
        json={
            "data": [
                {"id": "m1", "accountId": "ig1", "platform": "instagram", "commentCount": 2},
                {"id": "m2", "accountId": "ig1", "platform": "instagram", "commentCount": 0},
            ],
            "pagination": DONE,
        },
    )
    requests_mock.get(
        f"{API}/comments",
        [
            {"json": {"data": [{"id": "ig1:m1:c1"}], "pagination": {"nextCursor": "k2", "hasMore": True}}},
            {"json": {"data": [{"id": "ig1:m1:c2"}], "pagination": DONE}},
        ],
    )
    output = _read("comments")

    assert [(r["id"], r["post_id"], r["account_id"]) for r in _records(output)] == [("ig1:m1:c1", "m1", "ig1"), ("ig1:m1:c2", "m1", "ig1")]
    calls = _sent(requests_mock, "/comments")
    assert [c.qs["postid"] for c in calls] == [["m1"], ["m1"]]
    assert calls[0].qs["accountid"] == ["ig1"] and calls[1].qs["cursor"] == ["k2"]


def test_daily_metrics_both_attributions_within_v2_ranges(requests_mock):
    _mock_accounts(requests_mock, [ACCOUNTS[0]])
    requests_mock.get(f"{API}/metrics/accounts", json={"data": [{"date": "2026-11-01", "metrics": {"reach": 3}}], "pagination": DONE})
    output = _read("daily_metrics")

    assert sorted(r["attribution"] for r in _records(output)) == ["publish", "received"]
    days = {
        c.qs["attribution"][0]: (datetime.fromisoformat(c.qs["todate"][0]) - datetime.fromisoformat(c.qs["fromdate"][0])).days
        for c in _sent(requests_mock, "/metrics/accounts")
    }
    assert days == {"publish": 364, "received": 91}  # inclusive: 365 and 92 days; v2 allows 366 and 92


def test_logs_incremental_on_created_at_with_cursor_paging(requests_mock):
    requests_mock.get(
        f"{API}/logs",
        [
            {
                "json": {
                    "data": [{"id": "l1", "type": "publishing", "createdAt": "2026-11-01T10:00:00.000Z"}],
                    "pagination": {"nextCursor": "n2", "hasMore": True},
                }
            },
            {"json": {"data": [{"id": "l2", "type": "connections", "createdAt": "2026-11-02T10:00:00.000Z"}], "pagination": DONE}},
        ],
    )
    output = _read("logs", mode=SyncMode.incremental)

    assert [r["id"] for r in _records(output)] == ["l1", "l2"]
    calls = _sent(requests_mock, "/logs")
    assert calls[0].qs["type"] == ["publishing,connections,workflow_event,automation"]
    assert calls[0].qs["fromdate"][0].endswith("z") and calls[0].qs["todate"][0].endswith("z")
    assert calls[1].qs["cursor"] == ["n2"]
    assert "2026-11-02" in str(output.state_messages[-1].state.stream.stream_state.__dict__)


def test_creator_campaign_children_follow_the_campaigns(requests_mock):
    requests_mock.get(f"{API}/creator-campaigns", json={"data": [{"id": "cc1"}], "pagination": DONE})
    requests_mock.get(f"{API}/creator-campaigns/cc1/submissions", json={"data": [{"id": "s1", "viewsLatest": 10}], "pagination": DONE})
    output = _read("creator_campaign_submissions")
    assert [r["id"] for r in _records(output)] == ["s1"]


def test_facebook_post_reactions_per_facebook_post_by_meta_id(requests_mock):
    _mock_accounts(requests_mock)

    def metrics(request, context):
        acc = request.qs["accountid"][0]
        if request.qs["fromdate"][0].startswith("2025"):
            return {
                "data": [
                    {"externalPostId": f"z-{acc}-1", "platformPostId": f"page_{acc}_1"},
                    {"externalPostId": f"z-{acc}-2", "platformPostId": f"page_{acc}_2"},
                ],
                "pagination": DONE,
            }
        return {"data": [], "pagination": DONE}

    requests_mock.get(f"{API}/metrics/posts", json=metrics)
    requests_mock.get(
        f"{API}/accounts/fb1/posts/page_fb1_1/reactions",
        json={
            "platform": "facebook",
            "postId": "page_fb1_1",
            "total": 16,
            "byType": {"like": 12, "love": 0, "haha": 2, "wow": 0, "sad": 0, "angry": 2, "care": 0},
            "data": [],
            "pagination": DONE,
        },
    )
    # deleted post: Meta error
    requests_mock.get(f"{API}/accounts/fb1/posts/page_fb1_2/reactions", **_error(400, "platform_error", "platform_error"))
    output = _read("facebook_post_reactions")

    records = _records(output)
    assert [(r["account_id"], r["post_id"], r["postId"], r["byType"]["like"]) for r in records] == [("fb1", "z-fb1-1", "page_fb1_1", 12)]
    assert "data" not in records[0] and "pagination" not in records[0]
    assert not output.errors
    # only the Facebook account's posts are read
    assert {c.qs["accountid"][0] for c in _sent(requests_mock, "/metrics/posts")} == {"fb1"}


def test_instagram_online_followers_one_row_per_day_and_hour_for_instagram_only(requests_mock):
    _mock_accounts(requests_mock)
    requests_mock.get(
        f"{API}/metrics/insights",
        json={
            "data": [
                {"date": "2026-11-10", "breakdown": "hour", "dimension": "0", "metrics": {"online_followers": 127}},
                {"date": "2026-11-10", "breakdown": "hour", "dimension": "1", "metrics": {"online_followers": 129}},
            ],
            "pagination": DONE,
        },
    )
    output = _read("instagram_online_followers")

    assert [(r["account_id"], r["date"], r["dimension"], r["metrics"]["online_followers"]) for r in _records(output)] == [
        ("ig1", "2026-11-10", "0", 127),
        ("ig1", "2026-11-10", "1", 129),
    ]
    (call,) = _sent(requests_mock, "/metrics/insights")
    assert call.qs["accountid"] == ["ig1"] and call.qs["groupby"] == ["hour"] and call.qs["metrics"] == ["online_followers"]


def test_payment_required_402_fails_fast_as_config_error(requests_mock):
    _mock_accounts(requests_mock, [ACCOUNTS[0]])
    requests_mock.get(f"{API}/metrics/accounts", **_error(402, "payment_required", "invalid_request_error"))
    output = _read("daily_metrics", expecting_exception=True)

    assert output.errors[0].trace.error.failure_type.value == "config_error"
    assert "payment_required" in output.errors[0].trace.error.message
    assert len(_sent(requests_mock, "/metrics/accounts")) == 2  # one per attribution, no retries


def test_plan_without_analytics_fails_instead_of_skipping(requests_mock):
    """A plan gate is team-wide: the per-account 403 skip must not hide it."""
    _mock_accounts(requests_mock, [ACCOUNTS[0]])
    requests_mock.get(f"{API}/metrics/accounts", **_error(403, "feature_not_available", "permission_error"))
    output = _read("follower_stats", expecting_exception=True)

    assert not _records(output)
    assert output.errors[0].trace.error.failure_type.value == "config_error"


def test_key_without_scope_fails_instead_of_skipping(requests_mock):
    _mock_accounts(requests_mock, [ACCOUNTS[0]])
    requests_mock.get(f"{API}/comments/posts", **_error(403, "insufficient_permissions", "permission_error"))
    output = _read("commented_posts", expecting_exception=True)

    assert output.errors[0].trace.error.failure_type.value == "config_error"


def test_social_account_missing_scope_is_still_skipped(requests_mock):
    _mock_accounts(requests_mock, ACCOUNTS[:2])

    def posts(request, context):
        if request.qs["accountid"] == ["fb1"]:
            context.status_code = 403
            return {"error": {"code": "account_scope_missing", "type": "permission_error", "message": "account_scope_missing"}}
        return {"data": [{"id": "p1", "accountId": "ig1", "commentCount": 2}], "pagination": DONE}

    requests_mock.get(f"{API}/comments/posts", json=posts)
    output = _read("commented_posts")

    assert [r["id"] for r in _records(output)] == ["p1"] and not output.errors
