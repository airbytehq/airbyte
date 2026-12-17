import pytest
import requests_mock
import yaml
from freezegun import freeze_time
from . import test_streams as t

@freeze_time("2026-12-17")
@pytest.mark.parametrize("dates, missing", [
    ({"pnl_start_date": "2020-01-01"}, "MISSING_END_DATE"),
    ({"pnl_end_date": "2020-01-31"}, "MISSING_START_DATE"),
    ({"pnl_start_date": "2020-01-01", "pnl_end_date": "2020-01-31"}, None),
])
def test_400_is_not_a_success(dates, missing):
    manifest = yaml.safe_load(t.MANIFEST_PATH.read_text())
    config = t._credentials_config(sandbox=False)
    config.update(dates)
    url = f"https://quickbooks.api.intuit.com/v3/company/{t.REALM_ID}/reports/ProfitAndLoss"
    with requests_mock.Mocker() as mock:
        mock.get(url, status_code=400, json={"Fault": {"Error": [{"Message": "Invalid date"}], "type": "ValidationFault"}})
        output = t.read(t._source(config, manifest), config=config, catalog=t._catalog("profit_and_loss"), state=None)
        calls = list(mock.request_history)
    assert calls
    if missing:
        assert any(missing in r.url for r in calls)
    assert output.errors
    assert not output.records
