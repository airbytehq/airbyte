#
# Copyright (c) 2023 Airbyte, Inc., all rights reserved.
#
import gzip
import hashlib
import json
import logging
import time
import zlib
from typing import Any, Iterable, List, Mapping, MutableMapping, Optional, Tuple

import requests

from airbyte_cdk.models import FailureType, SyncMode
from airbyte_cdk.sources.streams import IncrementalMixin
from airbyte_cdk.sources.streams.core import StreamData
from airbyte_cdk.sources.streams.http import HttpStream
from airbyte_cdk.utils import AirbyteTracedException
from source_kyve.utils import query_endpoint


logger = logging.getLogger("airbyte")

# 1: Arweave
# 2: Irys
# 3: KYVE Storage-Provider
# 4: Turbo. It stores the bundles on Arweave.
# `query_endpoint` adds the `https://` prefix.
storage_provider_gateways = {
    "1": [
        "arweave.net/",
        "arweave.dev/",
        "c7fqu7cwmsb7dsibz2pqicn2gjwn35amtazqg642ettzftl3dk2a.arweave.net/",
        "hkz3zh4oo432n4pxnvylnqjm7nbyeitajmeiwtkttijgyuvfc3sq.arweave.net/",
    ],
    "2": [
        "arweave.net/",
        "gateway.irys.xyz/",
        "arweave.dev/",
        "c7fqu7cwmsb7dsibz2pqicn2gjwn35amtazqg642ettzftl3dk2a.arweave.net/",
        "hkz3zh4oo432n4pxnvylnqjm7nbyeitajmeiwtkttijgyuvfc3sq.arweave.net/",
    ],
    "3": ["storage.kyve.network/"],
    "4": [
        "arweave.net/",
        "arweave.dev/",
        "c7fqu7cwmsb7dsibz2pqicn2gjwn35amtazqg642ettzftl3dk2a.arweave.net/",
        "hkz3zh4oo432n4pxnvylnqjm7nbyeitajmeiwtkttijgyuvfc3sq.arweave.net/",
    ],
}

# Waits in seconds before the gateways of a bundle are tried again
gateway_retry_waits = (5, 10)


class KYVEStream(HttpStream, IncrementalMixin):
    url_base = None

    cursor_field = "offset"
    page_size = 100
    # Emit the state after each 1000 records, so that a failed sync keeps the bundles that it read
    state_checkpoint_interval = 1000

    # Set this as a noop.
    primary_key = None

    name = None

    def __init__(self, config: Mapping[str, Any], pool_data: Mapping[str, Any], **kwargs):
        # Here's where we set the variable from our input to pass it down to the source.
        self.pool_id = pool_data.get("id")
        self.name = f"pool_{self.pool_id}"

        super().__init__(**kwargs)
        self.runtime = pool_data.get("runtime")

        self.url_base = config["url_base"]
        # this is an ugly solution but has to parsed by source to be a single item
        self._offset = int(config["start_ids"])
        # The offset of the first page. `max_pages` counts from here.
        self._first_offset = self._offset

        self.page_size = config["page_size"]
        self.max_pages = config.get("max_pages", None)
        # For incremental querying
        self._cursor_value = None

    def get_json_schema(self) -> Mapping[str, Any]:
        # This is KYVE's default schema and won't be changed.
        schema = {
            "$schema": "http://json-schema.org/draft-04/schema#",
            "type": "object",
            "properties": {"key": {"type": "string"}, "value": {"type": "object"}},
            "required": ["key", "value"],
        }

        return schema

    def path(
        self, stream_state: Mapping[str, Any] = None, stream_slice: Mapping[str, Any] = None, next_page_token: Mapping[str, Any] = None
    ) -> str:
        return f"/kyve/v1/bundles/{self.pool_id}"

    def read_records(
        self,
        sync_mode: SyncMode,
        cursor_field: Optional[List[str]] = None,
        stream_slice: Optional[Mapping[str, Any]] = None,
        stream_state: Optional[Mapping[str, Any]] = None,
    ) -> Iterable[StreamData]:
        # Start at the saved offset. `next_page_token` then moves `_offset` forward page by page.
        if sync_mode != SyncMode.full_refresh and self._cursor_value is not None:
            self._offset = int(self._cursor_value)
        self._first_offset = self._offset

        # The CDK passes the same `stream_state` to `request_params` for every page, so a saved offset
        # in it would request the same page again.
        yield from super().read_records(
            sync_mode=sync_mode,
            cursor_field=cursor_field,
            stream_slice=stream_slice,
            stream_state={},
        )

    def request_params(
        self,
        stream_state: Mapping[str, Any],
        stream_slice: Mapping[str, Any] = None,
        next_page_token: Mapping[str, Any] = None,
    ) -> MutableMapping[str, Any]:
        # Set the pagesize in the request parameters
        params = {"pagination.limit": self.page_size}

        # Handle pagination by inserting the next page's token in the request parameters
        if next_page_token:
            params["next_page_token"] = next_page_token

        # In case we use incremental streaming, we start with the stored _offset
        offset = stream_state.get(self.cursor_field, self._offset) or 0

        params["pagination.offset"] = offset

        return params

    def parse_response(
        self,
        response: requests.Response,
        stream_state: Mapping[str, Any],
        stream_slice: Mapping[str, Any] = None,
        next_page_token: Mapping[str, Any] = None,
    ) -> Iterable[Mapping]:
        try:
            bundles = response.json().get("finalized_bundles")
        except IndexError:
            bundles = []

        for bundle in bundles:
            storage_id = bundle.get("storage_id")
            content, decompressed = self._download_bundle(storage_id, bundle.get("storage_provider_id"))

            # Compare hash of the downloaded data from Arweave with the hash from KYVE.
            # This is required to make sure, that the Arweave Gateway provided the correct data.
            # Legacy bundles (e.g. on the Korellia devnet) have an empty data_hash, so there is nothing to verify against.
            bundle_hash = bundle.get("data_hash")
            if bundle_hash:
                local_hash = hashlib.sha256(content).hexdigest()
                if local_hash != bundle_hash:
                    logger.error(f"Hash of bundle {storage_id} ({local_hash}) does not match the hash from KYVE ({bundle_hash})")
                    raise Exception(f"HASHES DO NOT MATCH for bundle {storage_id}")
            else:
                logger.warning(f"Bundle {storage_id} has no data_hash; skipping hash verification")
            decompressed_as_json = json.loads(decompressed)

            # extract the value from the key -> value mapping
            yield from decompressed_as_json

            # Move the state only after all records of the bundle are read
            self._cursor_value = bundle.get("id")

    @staticmethod
    def _download_bundle(storage_id: str, storage_provider_id: str) -> Tuple[bytes, bytes]:
        """Return the raw and the decompressed content from the first gateway that gives the bundle."""
        gateway_endpoints = storage_provider_gateways.get(storage_provider_id)
        if gateway_endpoints is None:
            logger.error(f"storage provider with id {storage_provider_id} is not supported ")
            raise Exception("unsupported storage provider")

        for wait in (*gateway_retry_waits, None):
            for endpoint in gateway_endpoints:
                response = query_endpoint(f"{endpoint}{storage_id}")
                if response is None:
                    continue
                if not response.content:
                    # gzip.decompress accepts an empty body without an error, and a bundle is never empty
                    logger.warning(f"Bundle {storage_id} from {endpoint} has an empty body")
                    continue
                try:
                    return response.content, gzip.decompress(response.content)
                except (OSError, EOFError, zlib.error) as e:
                    logger.warning(f"Decompressing bundle {storage_id} from {endpoint} failed with '{e}'")
            if wait is not None:
                logger.warning(f"No gateway gave bundle {storage_id}; trying all gateways again in {wait} seconds")
                time.sleep(wait)

        raise AirbyteTracedException(
            message=f"Could not download bundle {storage_id} from any gateway of storage provider {storage_provider_id}. Try the sync again later.",
            internal_message=f"Gateways tried: {', '.join(gateway_endpoints)}",
            failure_type=FailureType.transient_error,
        )

    def next_page_token(self, response: requests.Response) -> Optional[Mapping[str, Any]]:
        # in case we set a max_pages parameter we need to abort
        if self.max_pages and self._offset - self._first_offset + self.page_size >= self.max_pages * self.page_size:
            return

        json_response = response.json()
        next_key = json_response.get("pagination", {}).get("next_key")
        if next_key:
            self._offset += self.page_size
            return {"pagination.offset": self._offset}

    @property
    def state(self) -> Mapping[str, Any]:
        if self._cursor_value:
            return {self.cursor_field: self._cursor_value}
        else:
            return {self.cursor_field: self._offset}

    @state.setter
    def state(self, value: Mapping[str, Any]):
        self._cursor_value = value.get(self.cursor_field)
