#
# Copyright (c) 2023 Airbyte, Inc., all rights reserved.
#

import json
from uuid import UUID

import pytest
from azure.data.tables import EntityProperty
from azure.data.tables._deserialize import _convert_to_entity
from source_azure_table.streams import AzureTableStream

from airbyte_cdk.entrypoint import AirbyteEntrypoint
from airbyte_cdk.models import (
    AirbyteCatalog,
    AirbyteStream,
    ConfiguredAirbyteCatalog,
    ConfiguredAirbyteStream,
    DestinationSyncMode,
    SyncMode,
    Type,
)
from airbyte_cdk.test.state_builder import StateBuilder


# Tests
def test_discover(mocker, config, tables, source, logger):
    mocker.patch(
        "source_azure_table.azure_table.AzureTableReader.get_tables",
        return_value=tables,
    )

    catalog = source.discover(logger=logger, config=config)
    stream = catalog.streams[0]

    assert isinstance(catalog, AirbyteCatalog)
    assert len(catalog.streams) == 2
    assert stream.json_schema == {
        "$schema": "http://json-schema.org/draft-07/schema#",
        "type": "object",
        "additionalProperties": True,
        "properties": {"PartitionKey": {"type": "string"}},
    }
    assert stream.supported_sync_modes == [SyncMode.full_refresh, SyncMode.incremental]
    assert stream.source_defined_cursor is True
    assert stream.default_cursor_field == ["PartitionKey"]


def test_streams(mocker, config, tables, source, logger):
    mocker.patch(
        "source_azure_table.azure_table.AzureTableReader.get_tables",
        return_value=tables,
    )
    streams = source.streams(logger=logger, config=config)
    assert len(streams) == 2
    assert all(isinstance(stream, AzureTableStream) for stream in streams)


def test_stream_json_schema_matches_discover(mocker, source):
    stream = AzureTableStream(stream_name="AzureTable1", reader=mocker.Mock())

    assert stream.get_json_schema() == source.get_typed_schema


def test_read_full_refresh(mocker, config, tables, source, logger):
    mocker.patch("source_azure_table.azure_table.AzureTableReader.get_tables", return_value=tables)
    mocker.patch("source_azure_table.azure_table.AzureTableReader.get_table_client", return_value=mocker.Mock())
    rows = [{"PartitionKey": "1", "RowKey": "a"}, {"PartitionKey": "2", "RowKey": "b"}]
    read_table = mocker.patch("source_azure_table.azure_table.AzureTableReader.read_table", return_value=iter(rows))
    catalog = ConfiguredAirbyteCatalog(
        streams=[
            ConfiguredAirbyteStream(
                stream=AirbyteStream(
                    name="AzureTable1",
                    json_schema=source.get_typed_schema,
                    supported_sync_modes=[SyncMode.full_refresh, SyncMode.incremental],
                    source_defined_cursor=True,
                    default_cursor_field=["PartitionKey"],
                ),
                sync_mode=SyncMode.full_refresh,
                destination_sync_mode=DestinationSyncMode.append,
                cursor_field=[],
            )
        ]
    )

    messages = list(source.read(logger, config, catalog, state=[]))
    records = [message.record for message in messages if message.type == Type.RECORD]

    assert [record.data for record in records] == rows
    assert [record.stream for record in records] == ["AzureTable1", "AzureTable1"]
    read_table.assert_called_once()
    assert read_table.call_args.kwargs["filter_query"] is None


def test_read_incremental_uses_and_emits_state(mocker, config, tables, source, logger):
    mocker.patch("source_azure_table.azure_table.AzureTableReader.get_tables", return_value=tables)
    mocker.patch("source_azure_table.azure_table.AzureTableReader.get_table_client", return_value=mocker.Mock())
    rows = [{"PartitionKey": "2", "RowKey": "b"}, {"PartitionKey": "3", "RowKey": "c"}]
    read_table = mocker.patch("source_azure_table.azure_table.AzureTableReader.read_table", return_value=iter(rows))
    catalog = ConfiguredAirbyteCatalog(
        streams=[
            ConfiguredAirbyteStream(
                stream=AirbyteStream(
                    name="AzureTable1",
                    json_schema=source.get_typed_schema,
                    supported_sync_modes=[SyncMode.full_refresh, SyncMode.incremental],
                    source_defined_cursor=True,
                    default_cursor_field=["PartitionKey"],
                ),
                sync_mode=SyncMode.incremental,
                destination_sync_mode=DestinationSyncMode.append,
                cursor_field=["PartitionKey"],
            )
        ]
    )
    state = StateBuilder().with_stream_state("AzureTable1", {"PartitionKey": "1"}).build()

    messages = list(source.read(logger, config, catalog, state=state))
    records = [message.record for message in messages if message.type == Type.RECORD]
    state_messages = [message for message in messages if message.type == Type.STATE]

    assert [record.data for record in records] == rows
    assert state_messages[-1].state.stream.stream_state.__dict__ == {"PartitionKey": "3"}
    read_table.assert_called_once()
    assert read_table.call_args.kwargs["filter_query"] == "PartitionKey gt '1'"


@pytest.mark.parametrize(
    "sync_mode, cursor_field",
    [
        pytest.param(SyncMode.full_refresh, [], id="full_refresh"),
        pytest.param(SyncMode.incremental, ["PartitionKey"], id="incremental"),
    ],
)
def test_read_serializes_typed_properties(mocker, config, tables, source, logger, sync_mode, cursor_field):
    """The Azure SDK returns `TablesEntityDatetime`, `bytes`, `UUID` and `EntityProperty` values, which the CDK cannot serialize together."""
    mocker.patch("source_azure_table.azure_table.AzureTableReader.get_tables", return_value=tables)
    mocker.patch("source_azure_table.azure_table.AzureTableReader.get_table_client", return_value=mocker.Mock())
    entity = _convert_to_entity(
        {
            "PartitionKey": "1",
            "RowKey": "a",
            "CreatedOn": "2026-12-01T08:30:00.1234567Z",
            "CreatedOn@odata.type": "Edm.DateTime",
            "Payload": "aGVsbG8=",
            "Payload@odata.type": "Edm.Binary",
            "ExternalId": "c9da6455-213d-42c9-9a79-3e9149a57833",
            "ExternalId@odata.type": "Edm.Guid",
            "Total": "9007199254740993",
            "Total@odata.type": "Edm.Int64",
        }
    )
    assert type(entity["CreatedOn"]).__name__ == "TablesEntityDatetime"
    assert isinstance(entity["Payload"], bytes)
    assert isinstance(entity["ExternalId"], UUID)
    assert isinstance(entity["Total"], EntityProperty)
    mocker.patch("source_azure_table.azure_table.AzureTableReader.read_table", return_value=iter([entity]))
    catalog = ConfiguredAirbyteCatalog(
        streams=[
            ConfiguredAirbyteStream(
                stream=AirbyteStream(
                    name="AzureTable1",
                    json_schema=source.get_typed_schema,
                    supported_sync_modes=[SyncMode.full_refresh, SyncMode.incremental],
                    source_defined_cursor=True,
                    default_cursor_field=["PartitionKey"],
                ),
                sync_mode=sync_mode,
                destination_sync_mode=DestinationSyncMode.append,
                cursor_field=cursor_field,
            )
        ]
    )

    messages = list(source.read(logger, config, catalog, state=[]))
    records = [message for message in messages if message.type == Type.RECORD]

    assert [message.record.data for message in records] == [
        {
            "PartitionKey": "1",
            "RowKey": "a",
            "CreatedOn": "2026-12-01T08:30:00.123456+00:00",
            "Payload": "hello",
            "ExternalId": "c9da6455-213d-42c9-9a79-3e9149a57833",
            "Total": [9007199254740993, "Edm.Int64"],
        }
    ]
    assert [type(value) for value in records[0].record.data.values()] == [str, str, str, str, str, list]
    assert json.loads(AirbyteEntrypoint.airbyte_message_to_string(records[0]))["record"]["data"] == records[0].record.data
