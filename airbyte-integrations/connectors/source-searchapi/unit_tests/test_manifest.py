# Copyright (c) 2026 Airbyte, Inc., all rights reserved.

"""Behaviour tests for manifest.yaml against mocked SearchApi responses.

Response shapes are the ones SearchApi returns for engine=google and
engine=google_news (https://www.searchapi.io/docs/google), including the
inline base64 `favicon` and `thumbnail` images that the connector removes.
"""

import json
import logging
from pathlib import Path

import pytest
import yaml

from airbyte_cdk.models import FailureType, Status, SyncMode
from airbyte_cdk.sources.declarative.concurrent_declarative_source import ConcurrentDeclarativeSource
from airbyte_cdk.test.catalog_builder import CatalogBuilder, ConfiguredAirbyteStreamBuilder
from airbyte_cdk.test.entrypoint_wrapper import read


MANIFEST = yaml.safe_load((Path(__file__).parents[1] / "manifest.yaml").read_text())
SEARCH = "https://www.searchapi.io/api/v1/search"
ME = "https://www.searchapi.io/api/v1/me"
CONFIG = {"api_key": "test-key", "queries": ["airbyte connectors"]}
FAVICON = "data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAABAAAAAQCAYAAAAf8/9hAAAAK0lEQVR42mNk"
THUMBNAIL = "data:image/jpeg;base64,/9j/4AAQSkZJRgABAQAAAQABAAD/2wBDAAgGBgcGBQgHBwcJCQgKDBQNDAsL"


def _source(config, stream=None):
    builder = CatalogBuilder()
    if stream:
        builder = builder.with_stream(ConfiguredAirbyteStreamBuilder().with_name(stream).with_sync_mode(SyncMode.full_refresh))
    catalog = builder.build()
    return ConcurrentDeclarativeSource(source_config=MANIFEST, config=config, catalog=catalog, state=None), catalog


def _read(stream, config=CONFIG, expecting_exception=False):
    source, catalog = _source(config, stream)
    return read(source, config, catalog, expecting_exception=expecting_exception)


def _records(output):
    return [r.record.data for r in output.records]


def _searches(requests_mock):
    return [r for r in requests_mock.request_history if r.url.split("?")[0] == SEARCH]


def _google_page(query, positions, **extra):
    rows = [
        {
            "position": p,
            "title": f"Result {p} for {query}",
            "link": f"https://www.google.com/goto?url=https%3A%2F%2Fexample.com%2F{p}" if p % 2 else f"https://example.com/{p}",
            "domain": "example.com",
            "displayed_link": f"https://example.com › {p}",
            "source": "Example",
            "snippet": f"Snippet {p}",
            "snippet_highlighted_words": [query],
            "favicon": FAVICON,
        }
        for p in positions
    ]
    if rows:
        rows[0]["thumbnail"] = THUMBNAIL
    body = {
        "search_metadata": {"id": "search_abc", "status": "Success", "created_at": "2026-12-26T06:00:00Z"},
        "search_parameters": {"engine": "google", "q": query, "hl": "en", "gl": "us"},
        "search_information": {"query_displayed": query, "total_results": 73},
        "organic_results": rows,
        "inline_images": [{"title": "img", "thumbnail": THUMBNAIL, "source": {"favicon": FAVICON}}],
        "pagination": {"current": 1, "next": "https://www.google.com/search?q=x&start=10"},
    }
    body.update(extra)
    return body


def _news_page(query, positions):
    return {
        "search_metadata": {"id": "search_news", "status": "Success"},
        "search_parameters": {"engine": "google_news", "q": query},
        "organic_results": [
            {
                "position": p,
                "title": f"News {p}",
                "link": f"https://www.google.com/goto?url=https%3A%2F%2Fnews.example.com%2F{p}",
                "link_token": f"tok{p}",
                "source": "Example News",
                "date": "2 hours ago",
                "iso_date": "2026-12-26T04:00:00Z",
                "snippet": f"News snippet {p}",
                "favicon": FAVICON,
                "thumbnail": THUMBNAIL,
            }
            for p in positions
        ],
        "pagination": {"current": 1, "next": "https://www.google.com/search?tbm=nws&start=10"},
    }


def test_organic_results_one_request_per_query_and_page_with_bearer_auth(requests_mock):
    config = {**CONFIG, "queries": ["airbyte connectors", "data pipelines"], "pages": 2}
    requests_mock.get(SEARCH, json=lambda request, context: _google_page(request.qs["q"][0], range(1, 11)))
    output = _read("organic_results", config)

    records = _records(output)
    assert not output.errors
    assert len(records) == 40
    assert {(r["query"], r["page"]) for r in records} == {
        ("airbyte connectors", 1),
        ("airbyte connectors", 2),
        ("data pipelines", 1),
        ("data pipelines", 2),
    }
    assert [r["position"] for r in records if r["query"] == "data pipelines" and r["page"] == 2] == list(range(1, 11))
    assert isinstance(records[0]["page"], int)

    sent = _searches(requests_mock)
    assert len(sent) == 4
    assert sorted((r.qs["q"][0], r.qs["page"][0]) for r in sent) == [
        ("airbyte connectors", "1"),
        ("airbyte connectors", "2"),
        ("data pipelines", "1"),
        ("data pipelines", "2"),
    ]
    first = sent[0]
    assert first.headers["Authorization"] == "Bearer test-key"
    assert first.headers["User-Agent"] == "Airbyte"
    assert first.qs["engine"] == ["google"]
    assert first.qs["gl"] == ["us"]
    assert first.qs["hl"] == ["en"]
    assert "num" not in first.qs
    assert "tbs" not in first.qs


def test_pages_defaults_to_one(requests_mock):
    requests_mock.get(SEARCH, json=_google_page("airbyte connectors", range(1, 9)))
    output = _read("organic_results")

    assert not output.errors
    assert [r["page"] for r in _records(output)] == [1] * 8
    assert [r.qs["page"] for r in _searches(requests_mock)] == [["1"]]


def test_inline_images_never_reach_the_records(requests_mock):
    requests_mock.get(SEARCH, json=_google_page("airbyte connectors", range(1, 4)))
    records = _records(_read("organic_results"))

    assert len(records) == 3
    assert "data:image" not in json.dumps(records)
    assert all("favicon" not in r and "thumbnail" not in r for r in records)
    # Everything else is kept, redirect links included, with the domain beside them.
    assert records[0]["title"] == "Result 1 for airbyte connectors"
    assert records[0]["link"].startswith("https://www.google.com/goto?url=")
    assert records[0]["domain"] == "example.com"
    assert records[0]["snippet_highlighted_words"] == ["airbyte connectors"]


def test_news_results_use_the_news_engine_and_drop_images(requests_mock):
    requests_mock.get(SEARCH, json=_news_page("airbyte", range(1, 11)))
    output = _read("news_results")

    records = _records(output)
    assert not output.errors
    assert len(records) == 10
    assert "data:image" not in json.dumps(records)
    assert records[0] == {
        "query": "airbyte connectors",
        "page": 1,
        "position": 1,
        "title": "News 1",
        "link": "https://www.google.com/goto?url=https%3A%2F%2Fnews.example.com%2F1",
        "link_token": "tok1",
        "source": "Example News",
        "date": "2 hours ago",
        "iso_date": "2026-12-26T04:00:00Z",
        "snippet": "News snippet 1",
    }
    (sent,) = _searches(requests_mock)
    assert sent.qs["engine"] == ["google_news"]
    assert sent.qs["q"] == ["airbyte connectors"]


def test_optional_settings_are_sent_only_when_set(requests_mock):
    requests_mock.get(SEARCH, json=_google_page("airbyte connectors", range(1, 3)))
    _read("organic_results")
    (plain,) = _searches(requests_mock)
    assert "location" not in plain.qs
    assert "time_period" not in plain.qs

    requests_mock.reset_mock()
    config = {**CONFIG, "gl": "br", "hl": "pt-br", "location": "Sao Paulo, State of Sao Paulo, Brazil", "time_period": "last_week"}
    _read("organic_results", config)
    (tuned,) = _searches(requests_mock)
    assert tuned.qs["gl"] == ["br"]
    assert tuned.qs["hl"] == ["pt-br"]
    assert tuned.qs["location"] == ["sao paulo, state of sao paulo, brazil"]
    assert tuned.qs["time_period"] == ["last_week"]


def test_zero_results_is_an_empty_stream_not_an_error(requests_mock):
    requests_mock.get(
        SEARCH,
        json={
            "search_metadata": {"id": "search_0", "status": "Success"},
            "search_parameters": {"engine": "google", "q": "airbyte connectors"},
            "error": "Google didn't return any results.",
        },
    )
    output = _read("organic_results")

    assert not output.errors
    assert _records(output) == []


def test_success_status_without_results_is_empty_too(requests_mock):
    requests_mock.get(SEARCH, json={"search_metadata": {"id": "search_1", "status": "Success"}, "search_parameters": {"engine": "google"}})
    output = _read("organic_results")

    assert not output.errors
    assert _records(output) == []


def test_any_other_error_on_a_200_fails_the_sync(requests_mock):
    requests_mock.get(
        SEARCH, json={"search_metadata": {"id": "search_2", "status": "Error"}, "error": "Something went wrong while fetching the results."}
    )
    output = _read("organic_results", expecting_exception=True)

    assert _records(output) == []
    assert output.errors, "a failed search must fail the sync, not finish green with zero records"
    messages = " ".join(e.trace.error.message + " " + (e.trace.error.internal_message or "") for e in output.errors)
    assert "Something went wrong" in messages
    assert "test-key" not in messages


@pytest.mark.parametrize("status", [401, 403])
def test_refused_key_fails_as_a_config_error(requests_mock, status):
    requests_mock.get(SEARCH, status_code=status, json={"error": "Invalid API key."})
    output = _read("organic_results", expecting_exception=True)

    assert _records(output) == []
    errors = [e.trace.error for e in output.errors]
    assert errors
    assert all(e.failure_type == FailureType.config_error for e in errors)
    assert any("rejected the API key" in e.message for e in errors)
    assert "test-key" not in " ".join(e.message + " " + (e.internal_message or "") for e in errors)


def test_refused_parameter_fails_with_searchapis_sentence(requests_mock):
    requests_mock.get(SEARCH, status_code=400, json={"error": "Unsupported value `zz` in gl parameter."})
    output = _read("organic_results", {**CONFIG, "gl": "zz"}, expecting_exception=True)

    errors = [e.trace.error for e in output.errors]
    assert errors
    assert all(e.failure_type == FailureType.config_error for e in errors)
    assert any("Unsupported value `zz` in gl parameter." in e.message for e in errors)


def test_rate_limit_is_retried(requests_mock):
    requests_mock.get(
        SEARCH,
        [
            {"status_code": 429, "headers": {"Retry-After": "0"}, "json": {"error": "Rate limit exceeded."}},
            {"json": _google_page("airbyte connectors", range(1, 3))},
        ],
    )
    output = _read("organic_results")

    assert not output.errors
    assert [r["position"] for r in _records(output)] == [1, 2]
    assert len(_searches(requests_mock)) == 2


@pytest.mark.parametrize("status_code", [500, 502, 503, 504])
@pytest.mark.parametrize("body", [{}, {"json": {"error": "Something went wrong."}}], ids=["empty", "error-body"])
def test_server_error_is_retried(requests_mock, body, status_code):
    requests_mock.get(SEARCH, [{"status_code": status_code, **body}, {"json": _google_page("airbyte connectors", range(1, 2))}])
    output = _read("organic_results")

    assert not output.errors
    assert len(_records(output)) == 1


def test_timeout_fails_the_sync(requests_mock):
    import requests

    requests_mock.get(SEARCH, exc=requests.exceptions.ConnectTimeout)
    output = _read("organic_results", expecting_exception=True)

    assert _records(output) == []
    assert output.errors


def test_row_without_a_title_is_kept(requests_mock):
    page = _google_page("airbyte connectors", range(1, 3))
    del page["organic_results"][0]["title"]
    requests_mock.get(SEARCH, json=page)
    records = _records(_read("organic_results"))

    assert len(records) == 2
    assert records[0]["link"]
    assert "title" not in records[0]


def test_account_stream_reads_usage_without_a_search(requests_mock):
    requests_mock.get(
        ME,
        json={
            "account": {"remaining_credits": 1234, "monthly_allowance": 10000},
            "api_usage": {"searches_this_hour": 3, "hourly_rate_limit": 1000},
        },
    )
    output = _read("account")

    assert not output.errors
    assert _records(output) == [
        {
            "account": {"remaining_credits": 1234, "monthly_allowance": 10000},
            "api_usage": {"searches_this_hour": 3, "hourly_rate_limit": 1000},
        }
    ]
    assert _searches(requests_mock) == []
    (sent,) = requests_mock.request_history
    assert sent.headers["Authorization"] == "Bearer test-key"


def test_check_uses_the_account_endpoint_not_a_search(requests_mock):
    requests_mock.get(ME, json={"account": {"remaining_credits": 1}, "api_usage": {}})
    source, _ = _source(CONFIG)
    result = source.check(logging.getLogger("airbyte"), CONFIG)

    assert result.status == Status.SUCCEEDED
    assert _searches(requests_mock) == []
    assert [r.url.split("?")[0] for r in requests_mock.request_history] == [ME]


def test_check_fails_on_a_refused_key(requests_mock):
    requests_mock.get(ME, status_code=401, json={"error": "Invalid API key."})
    source, _ = _source(CONFIG)
    result = source.check(logging.getLogger("airbyte"), CONFIG)

    assert result.status == Status.FAILED
    assert "rejected the API key" in result.message
    assert "test-key" not in result.message
