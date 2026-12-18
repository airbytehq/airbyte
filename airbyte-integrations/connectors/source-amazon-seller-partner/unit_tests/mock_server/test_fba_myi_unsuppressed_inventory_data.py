# Copyright (c) 2026 Airbyte, Inc., all rights reserved.

import gzip
from http import HTTPStatus

from freezegun import freeze_time
from jsonschema import Draft7Validator

from airbyte_cdk.models import SyncMode
from airbyte_cdk.test.entrypoint_wrapper import discover
from airbyte_cdk.test.mock_http import HttpMocker, HttpResponse

from ..conftest import get_source
from ..integration.config import NOW, ConfigBuilder
from ..integration.request_builder import RequestBuilder
from ..integration.response_builder import build_response
from ..integration.utils import mock_auth, read_output


_STREAM_NAME = "GET_FBA_MYI_UNSUPPRESSED_INVENTORY_DATA"


@freeze_time(NOW.isoformat())
@HttpMocker()
def test_discovered_schema_covers_inventory_columns_emitted_from_report(http_mocker: HttpMocker) -> None:
    report_id = "inventory-report"
    document_id = "inventory-document"
    download_url = "https://example.com/inventory.tsv.gz"
    report = b"sku\tafn-fc-transfer-quantity\tafn-onhand-buyable-quantity\tstore\nsample-sku\t12\t34\tUS\n"

    mock_auth(http_mocker)
    http_mocker.post(
        RequestBuilder.create_report_endpoint(_STREAM_NAME).build(), build_response({"reportId": report_id}, HTTPStatus.ACCEPTED)
    )
    http_mocker.get(
        RequestBuilder.check_report_status_endpoint(report_id).build(),
        build_response({"reportId": report_id, "processingStatus": "DONE", "reportDocumentId": document_id}, HTTPStatus.OK),
    )
    http_mocker.get(
        RequestBuilder.get_document_download_url_endpoint(document_id).build(),
        build_response({"url": download_url, "compressionAlgorithm": "GZIP"}, HTTPStatus.OK),
    )
    http_mocker.get(RequestBuilder.download_document_endpoint(download_url).build(), HttpResponse(gzip.compress(report), HTTPStatus.OK))

    config = ConfigBuilder()
    output = read_output(config, _STREAM_NAME, SyncMode.full_refresh)
    (message,) = output.records
    inventory_columns = {"afn-fc-transfer-quantity": "12", "afn-onhand-buyable-quantity": "34", "store": "US"}
    assert message.record.data == {"sku": "sample-sku", **inventory_columns, "dataEndTime": "2023-01-30"}

    discovered_catalog = discover(get_source(config.build()), config.build()).catalog.catalog
    schema = next(stream.json_schema for stream in discovered_catalog.streams if stream.name == _STREAM_NAME)
    missing_columns = inventory_columns.keys() - schema["properties"].keys()
    assert not missing_columns
    for field in inventory_columns:
        assert set(schema["properties"][field]["type"]) == {"null", "string"}
    Draft7Validator(schema).validate(message.record.data)
