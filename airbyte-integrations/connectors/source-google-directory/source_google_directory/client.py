#
# Copyright (c) 2023 Airbyte, Inc., all rights reserved.
#


from typing import Any, Dict, Generator, Mapping, Tuple

from airbyte_cdk.models import AirbyteStream, SyncMode
from airbyte_cdk.sources.utils.schema_helpers import ResourceSchemaLoader

from .api import API, GroupMembersAPI, GroupsAPI, UsersAPI


class Client:
    """Reads the streams through the Google Directory API.

    The CDK removed `airbyte_cdk.sources.deprecated.client.BaseClient`, so this class keeps the parts of it
    that the connector used: stream discovery from the `schemas/` folder and full refresh reads.
    """

    def __init__(self, credentials: Mapping[str, Any] = None, credentials_json: str = None, email: str = None):
        # supporting old config format
        if not credentials:
            credentials = {"credentials_json": credentials_json, "email": email}
        self._api = API(credentials)
        self._apis = {"users": UsersAPI(self._api), "groups": GroupsAPI(self._api), "group_members": GroupMembersAPI(self._api)}
        self._schema_loader = ResourceSchemaLoader(__name__.split(".")[0])

    def health_check(self) -> Tuple[bool, str]:
        alive = True
        error_msg = None

        try:
            params = {"customer": "my_customer"}
            self._api.get(name="users", params=params)
        except Exception as error:
            alive = False
            error_msg = repr(error)

        return alive, error_msg

    def read_stream(self, stream: AirbyteStream) -> Generator[Dict[str, Any], None, None]:
        api = self._apis.get(stream.name)
        if not api:
            raise ValueError(f"Client does not know how to read stream `{stream.name}`")
        for record in api.list(fields=list(stream.json_schema.get("properties", {}).keys())):
            yield dict(record)

    @property
    def streams(self) -> Generator[AirbyteStream, None, None]:
        for name in self._apis:
            yield AirbyteStream(
                name=name,
                json_schema=self._schema_loader.get_schema(name),
                supported_sync_modes=[SyncMode.full_refresh],
                source_defined_cursor=False,
                source_defined_primary_key=[["id"]],
            )
