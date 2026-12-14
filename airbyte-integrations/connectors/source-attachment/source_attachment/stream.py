"""Use CDK's file read loop with the existing attachment record schema."""

from copy import deepcopy

from airbyte_cdk.models import SyncMode
from airbyte_cdk.sources.file_based.availability_strategy import AbstractFileBasedAvailabilityStrategy
from airbyte_cdk.sources.file_based.stream import DefaultFileBasedStream

from .spec import SCHEMA


class AttachmentAvailability(AbstractFileBasedAvailabilityStrategy):
    def check_availability(self, stream, logger, source=None):
        # Source check/open validates queue and mappings; availability never downloads or claims.
        return True, None

    def check_availability_and_parsability(self, stream, logger, source=None):
        return self.check_availability(stream, logger, source)


class AttachmentStream(DefaultFileBasedStream):
    def compute_slices(self):
        slices = super().compute_slices()
        # CDK's generic empty slice lacks the files key expected by its file read loop.
        return slices or [{self.FILES_KEY: []}]

    @property
    def cursor_field(self):
        return []

    def get_json_schema(self):
        return deepcopy(SCHEMA)

    def as_airbyte_stream(self):
        stream = super().as_airbyte_stream()
        stream.supported_sync_modes = [SyncMode.full_refresh]
        stream.source_defined_primary_key = [["attachment_row_id"]]
        return stream
