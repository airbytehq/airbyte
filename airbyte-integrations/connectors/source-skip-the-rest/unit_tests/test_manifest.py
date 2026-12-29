"""Runs the whole manifest against mocked answers of the API."""

from pathlib import Path

import freezegun
import pytest
import yaml
from airbyte_cdk.models import SyncMode
from airbyte_cdk.sources.declarative.concurrent_declarative_source import ConcurrentDeclarativeSource
from airbyte_cdk.test.catalog_builder import CatalogBuilder
from airbyte_cdk.test.entrypoint_wrapper import read
from airbyte_cdk.test.state_builder import StateBuilder


API = "https://skiptherest.com/api"
MANIFEST = yaml.safe_load((Path(__file__).parent.parent / "manifest.yaml").read_text())

COST = {
    "tool": "acme",
    "name": "Acme",
    "page": "https://skiptherest.com/tools/acme?people=7",
    "for": "7 people",
    "costs": {
        "says": "$84 a month, or $840 for a year at once",
        "a_month": 84,
        "a_year": 1008,
        "currency": "usd",
        "plan": "Standard",
        "a_year_at_once": {"says": "$840 for a year at once", "plan": "Standard", "saves_a_year": 168, "currency": "usd"},
        "paid": "by the month",
        "how": "Standard: 7 people at $12 a month.",
        "seen_at": [{"page": "https://acme.test/pricing", "words": "$12 /seat/mo", "seen": "2026-12-27"}],
    },
}
CHANGE = {
    "day": "2026-12-20",
    "tool": "acme",
    "name": "Acme",
    "what": "price",
    "says": "Standard went from $10 to $12",
    "was": "$10",
    "now": "$12",
    "dearer": True,
}


def sync(stream, state=None, expecting_exception=False, mode=SyncMode.full_refresh, **config):
    config = {"software": [{"tool": "acme", "people": 7}], **config}
    catalog = CatalogBuilder().with_stream(stream, mode).build()
    source = ConcurrentDeclarativeSource(catalog=catalog, config=config, state=state, source_config=MANIFEST)
    return read(source, config, catalog, state, expecting_exception)


def rows(output):
    return [r.record.data for r in output.records]


def test_one_row_per_tool_and_team_size(requests_mock):
    # Each price answers to its own tool and team size alone: a request with another number finds no mock and fails
    requests_mock.get(f"{API}/cost?tool=acme&people=7", json=COST)
    requests_mock.get(f"{API}/cost?tool=acme&people=20", json={**COST, "costs": {**COST["costs"], "a_month": 240, "a_year": 2880}})
    out = rows(
        sync(
            "software_costs",
            software=[{"tool": "acme", "people": 7}, {"tool": "acme", "people": 20}],
        )
    )
    assert sorted((r["people"], r["a_month"], r["a_year"]) for r in out) == [(7, 84, 1008), (20, 240, 2880)]
    row = next(r for r in out if r["people"] == 7)
    assert row["a_year_at_once"]["saves_a_year"] == 168
    assert row["seen_at"][0]["page"] == "https://acme.test/pricing"
    assert len(row["read_on"]) == 10
    assert "costs" not in row and "for" not in row


@pytest.mark.parametrize(
    "pay, sent",
    [
        (None, None),
        ("Whatever costs least over a year", "year"),
        ("Only what can be stopped any month", "month"),
    ],
)
def test_the_way_of_paying(requests_mock, pay, sent):
    mock = requests_mock.get(f"{API}/cost", json=COST)
    sync("software_costs", **({"pay": pay} if pay else {}))
    assert mock.last_request.qs.get("pay") == ([sent] if sent else None)


def test_a_price_that_is_not_known(requests_mock):
    requests_mock.get(f"{API}/cost", json={"tool": "acme", "name": "Acme", "costs": {"says": "on request"}})
    (row,) = rows(sync("software_costs"))
    assert row["says"] == "on request"
    assert row.get("a_month") is None


def test_an_unknown_tool_fails_in_the_words_of_the_api(requests_mock):
    requests_mock.get(f"{API}/cost", status_code=404, json={"error": "We don't have it."})
    output = sync("software_costs", expecting_exception=True)
    assert not output.records
    error = next(e.trace.error for e in output.errors if "We don't have it." in e.trace.error.message)
    assert error.failure_type.value == "config_error"


def test_changes_are_read_on_from_the_last_day(requests_mock):
    mock = requests_mock.get(f"{API}/changed", json={"since": "2026-12-01", "changes": [CHANGE]})
    first = sync("software_changes", mode=SyncMode.incremental, start_date="2026-12-01")
    assert mock.last_request.qs["since"] == ["2026-12-01"]
    assert rows(first)[0]["dearer"] is True

    state = StateBuilder().with_stream_state("software_changes", first.most_recent_state.stream_state).build()
    sync("software_changes", mode=SyncMode.incremental, state=state, start_date="2026-12-01")
    assert mock.last_request.qs["since"] == ["2026-12-20"]


def asked_since(mock):
    """The last `since` sent for each tool."""
    return {r.qs["tool"][0]: r.qs["since"][0] for r in mock.request_history}


def test_each_tool_keeps_its_own_cursor(requests_mock):
    acme = requests_mock.get(f"{API}/changed?tool=acme", json={"changes": [CHANGE]})
    other = requests_mock.get(f"{API}/changed?tool=other", json={"changes": [{**CHANGE, "tool": "other", "day": "2026-12-05"}]})
    config = {"software": [{"tool": "acme", "people": 7}, {"tool": "other", "people": 7}], "start_date": "2026-12-01"}
    first = sync("software_changes", mode=SyncMode.incremental, **config)
    assert asked_since(acme) == {"acme": "2026-12-01"}
    assert asked_since(other) == {"other": "2026-12-01"}

    state = StateBuilder().with_stream_state("software_changes", first.most_recent_state.stream_state).build()
    sync("software_changes", mode=SyncMode.incremental, state=state, **config)
    assert asked_since(acme) == {"acme": "2026-12-20"}
    assert asked_since(other) == {"other": "2026-12-05"}


def test_a_long_pause_skips_no_changes(requests_mock):
    """Without a start date in the config, a saved state of more than 30 days old is still where the next sync begins."""
    mock = requests_mock.get(f"{API}/changed", json={"changes": [CHANGE]})
    with freezegun.freeze_time("2026-12-21"):
        first = sync("software_changes", mode=SyncMode.incremental)
    state = StateBuilder().with_stream_state("software_changes", first.most_recent_state.stream_state).build()
    with freezegun.freeze_time("2027-03-01"):
        sync("software_changes", mode=SyncMode.incremental, state=state)
    assert mock.last_request.qs["since"] == ["2026-12-20"]


def test_kinds(requests_mock):
    requests_mock.get(f"{API}/kinds", json={"kinds": [{"kind": "hours", "name": "Time tracking", "tools": 12}]})
    assert rows(sync("kinds"))[0]["kind"] == "hours"
