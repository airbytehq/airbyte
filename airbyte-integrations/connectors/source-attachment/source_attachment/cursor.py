"""CDK progress adapter; PostgreSQL remains the authority for file eligibility."""

from datetime import UTC, datetime

from airbyte_cdk.sources.file_based.stream.cursor import AbstractFileBasedCursor


class AttachmentCursor(AbstractFileBasedCursor):
    def __init__(self, stream_config, **kwargs):
        self._started_at = datetime.now(UTC)

    def add_file(self, file):
        # A source record is not an upload acknowledgment or an Airbyte commit.
        pass

    def set_initial_state(self, value):
        # Neither old modified-time cursors nor a completed full-refresh state own this queue.
        pass

    def get_state(self):
        return {"queue_managed": True}

    def get_start_time(self):
        return self._started_at

    def get_files_to_sync(self, all_files, logger):
        return all_files
