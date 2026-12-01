# Copyright (c) 2026 Airbyte, Inc., all rights reserved.

from collections.abc import Iterable, Mapping
from typing import Any
from urllib.parse import parse_qs, urlsplit

import requests

from airbyte_cdk.sources.declarative.extractors.record_extractor import RecordExtractor


_CANDIDATE_IDENTITY_FIELDS = ("user_id", "user_email", "user_first_name", "user_full_name", "user_last_name")
_TASK_FREE_TEXT_FIELDS = ("candidate_notes", "candidate_feedback")


def _retain_only_user_uuid(record: dict[str, Any]) -> None:
    for field in _CANDIDATE_IDENTITY_FIELDS:
        record.pop(field, None)

    user = record.get("user")
    if user is not None:
        uuid = user.get("uuid") if isinstance(user, dict) else None
        record["user"] = {"uuid": uuid} if isinstance(uuid, str) else {}


def _redact_candidate_pii(result: dict[str, Any]) -> None:
    _retain_only_user_uuid(result)
    result.pop("address", None)
    result.pop("exit_interview", None)

    transcript = result.get("user_transcript")
    if isinstance(transcript, dict):
        _retain_only_user_uuid(transcript)
        transcript.pop("finalizer", None)
        transcript.pop("finalizer_id", None)
        transcript.pop("notes", None)
        summary = transcript.get("summary")
        if isinstance(summary, dict):
            summary.pop("user", None)
            summary.pop("finalizer", None)

    tasks = result.get("scenario_tasks")
    if isinstance(tasks, list):
        for task in tasks:
            if isinstance(task, dict):
                for field in _TASK_FREE_TEXT_FIELDS:
                    task.pop(field, None)


def _parse_results_body(response: requests.Response) -> dict[str, Any]:
    try:
        body = response.json()
    except requests.exceptions.JSONDecodeError:
        raise ValueError("TrueAbility /results did not return valid JSON") from None

    if not isinstance(body, dict) or not isinstance(body.get("results"), list):
        raise ValueError("TrueAbility /results did not return a results array")
    return body


def _validate_pagination(meta: Any, *, requested_page: int, has_results: bool) -> bool:
    """Validate pagination metadata and return True when records should be emitted."""
    if requested_page == 1 and not has_results and meta is None:
        return False

    if not isinstance(meta, dict) or type(meta.get("current_page")) is not int or type(meta.get("total_pages")) is not int:
        raise ValueError("TrueAbility /results did not return valid pagination metadata")

    current_page, total_pages = meta["current_page"], meta["total_pages"]
    if current_page != requested_page:
        raise ValueError(f"TrueAbility returned page {current_page} when page {requested_page} was requested")
    if not has_results:
        if requested_page == 1 and total_pages in (0, 1):
            return False
        raise ValueError(f"TrueAbility returned an unexpected empty page ({requested_page} of {total_pages})")
    if not 1 <= requested_page <= total_pages:
        raise ValueError(f"TrueAbility returned invalid pagination bounds for page {requested_page}")
    return True


def _validate_result_record(result: Any) -> dict[str, Any]:
    if not isinstance(result, dict) or type(result.get("id")) is not int:
        raise ValueError("TrueAbility result has no numeric assessment id")
    return result


class TrueAbilityResultsExtractor(RecordExtractor):
    """Extract results, validate page metadata, strip candidate PII, and wrap as {id, payload}."""

    def extract_records(self, response: requests.Response) -> Iterable[Mapping[str, Any]]:
        body = _parse_results_body(response)
        results = body["results"]
        requested_page = int(parse_qs(urlsplit(response.request.url).query).get("page", ["1"])[0])
        if not _validate_pagination(body.get("meta"), requested_page=requested_page, has_results=bool(results)):
            return

        for raw_result in results:
            result = _validate_result_record(raw_result)
            _redact_candidate_pii(result)
            yield {"id": result["id"], "payload": result}
