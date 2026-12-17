from urllib.parse import parse_qs, urlsplit

import pytest
import requests_mock
import yaml
from freezegun import freeze_time

from . import test_streams as t


REPORT = {
    "Header": {"ReportName": "ProfitAndLoss"},
    "Columns": {"Column": [{"ColTitle": "Total"}]},
    "Rows": {"Row": [{"type": "Data", "ColData": [{"value": "123.45"}]}]},
}


@pytest.mark.parametrize(
    "dates, expected",
    [
        ({}, ("2026-11-01", "2026-11-30")),
        ({"pnl_start_date": "2020-01-01", "pnl_end_date": "2020-03-31"}, ("2020-01-01", "2020-03-31")),
    ],
)
@freeze_time("2026-12-17")
def test_report_requests_and_raw_records(dates, expected):
    manifest = yaml.safe_load(t.MANIFEST_PATH.read_text())
    config = t._credentials_config(sandbox=False)
    config.update(dates)
    url = f"https://quickbooks.api.intuit.com/v3/company/{t.REALM_ID}/reports/ProfitAndLoss"
    with requests_mock.Mocker() as mock:
        mock.get(url, json=REPORT)
        output = t.read(t._source(config, manifest), config=config, catalog=t._catalog("profit_and_loss"), state=None)
        calls = list(mock.request_history)
    assert not output.errors
    assert len(output.records) == 2
    assert all(record.record.data == REPORT for record in output.records)
    params = [parse_qs(urlsplit(call.url).query) for call in calls]
    assert len(params) == 2
    assert {p["accounting_method"][0] for p in params} == {"Cash", "Accrual"}
    assert all(p["start_date"] == [expected[0]] and p["end_date"] == [expected[1]] for p in params)


@freeze_time("2026-12-17")
def test_report_basis_is_preserved():
    manifest = yaml.safe_load(t.MANIFEST_PATH.read_text())
    config = t._credentials_config(sandbox=False)
    url = f"https://quickbooks.api.intuit.com/v3/company/{t.REALM_ID}/reports/ProfitAndLoss"

    def report_for_request(request, context):
        basis = parse_qs(urlsplit(request.url).query)["accounting_method"][0]
        return {"Header": {"ReportName": "ProfitAndLoss", "ReportBasis": basis}, "Columns": {}, "Rows": {}}

    with requests_mock.Mocker() as mock:
        mock.get(url, json=report_for_request)
        output = t.read(t._source(config, manifest), config=config, catalog=t._catalog("profit_and_loss"), state=None)
    assert not output.errors
    assert {record.record.data["Header"]["ReportBasis"] for record in output.records} == {"Cash", "Accrual"}
