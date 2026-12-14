"""Adapt queue claims and private downloads to CDK's file-transfer interface."""

from contextlib import contextmanager
from pathlib import Path

from airbyte_cdk.models import AirbyteRecordMessageFileReference
from airbyte_cdk.sources.file_based.file_based_stream_reader import AbstractFileBasedStreamReader
from airbyte_cdk.sources.file_based.file_record_data import FileRecordData
from airbyte_cdk.sources.file_based.remote_file import RemoteFile
from pydantic.v1 import Field

from .config import AttachmentError
from .diagnostics import AttachmentAttemptLogs, build_file_error_event
from .download import Authentication, HttpTransport, ProviderAdapter, download_file
from .errors import AttachmentDownloadError, AttachmentMetadataError, build_fatal_error
from .metadata_errors import classify_metadata_error
from .queue import PostgresQueue
from .resolver import RecordResolver
from .spec import AttachmentSpec, parse_attachment_spec

PREFETCH_FILES = 100


class AttachmentRecordData(FileRecordData):
    attachment_row_id: str
    processing_token: str
    sha256: str
    folder: str = Field(default="", exclude=True)
    file_name: str = Field(default="", exclude=True)
    source_uri: str = Field(default="", exclude=True)


class AttachmentStreamReader(AbstractFileBasedStreamReader):
    def __init__(
        self, *, queue_factory=PostgresQueue, resolver_factory=RecordResolver, transport_factory=HttpTransport
    ):
        super().__init__()
        self.queue_factory = queue_factory
        self.resolver_factory = resolver_factory
        self.transport_factory = transport_factory
        self.queue = self.resolver = self.transport = self.adapter = None
        self.previews = []
        self.positions = {}
        self.prefetched_groups = set()
        self.staging_root = None
        self.diagnostics = None

    @AbstractFileBasedStreamReader.config.setter
    def config(self, value):
        if not isinstance(value, AttachmentSpec):
            raise TypeError("Expected attachment specification")
        self._config = value

    @contextmanager
    def track_attempt(self, logger):
        self.diagnostics = AttachmentAttemptLogs(logger)
        try:
            self.diagnostics.start()
            yield
        except BaseException:
            self.stop_attempt()
            raise
        else:
            self.diagnostics.finish("completed")
        finally:
            self.diagnostics = None

    def stop_attempt(self):
        if self.diagnostics is not None:
            self.diagnostics.finish("stopped")

    @contextmanager
    def open_read(self, config, staging_root):
        self.config = parse_attachment_spec(config)
        attachment = self.config.attachment_config
        self.previews, self.positions, self.prefetched_groups = [], {}, set()
        self.staging_root = staging_root
        try:
            self.queue = self.queue_factory(attachment)
            self.queue.begin()
            self.resolver = self.resolver_factory(attachment, self.queue.conn)
            self.transport = self.transport_factory(attachment, Authentication(attachment))
            self.adapter = ProviderAdapter(attachment, self.transport)
            yield
        finally:
            self.close_resources()

    def close_resources(self):
        try:
            if self.resolver is not None:
                self.resolver.close()
        finally:
            try:
                if self.queue is not None:
                    self.queue.close()
            finally:
                self.queue = self.resolver = self.transport = self.adapter = None
                self.previews, self.positions, self.prefetched_groups = [], {}, set()
                self.staging_root = None

    def get_matching_files(self, globs, prefix, logger):
        if self.queue is None:
            self.stop_attempt()
            raise build_fatal_error(RuntimeError("Attachment read is not open"))
        try:
            self.previews = self.queue.preview(self.config.attachment_config.max_files)
            self.positions = {row.id: position for position, row in enumerate(self.previews)}
            return [RemoteFile(uri=row.id, last_modified=row.created_at) for row in self.previews]
        except Exception as error:
            self.stop_attempt()
            raise build_fatal_error(error) from None

    def prefetch_metadata(self, attachment_id):
        group = self.positions[attachment_id] // PREFETCH_FILES
        if group in self.prefetched_groups:
            return
        start = group * PREFETCH_FILES
        references = [row.source_ref for row in self.previews[start : start + PREFETCH_FILES]]
        try:
            self.resolver.prefetch(references)
        except Exception as error:
            raise classify_metadata_error(error) from None
        self.prefetched_groups.add(group)

    def open_file(self, file, mode, encoding, logger):
        # This connector only supports file transfer, never parsing a staged file into records.
        self.stop_attempt()
        raise build_fatal_error(AttachmentError("FILE_TRANSFER_REQUIRED", blocked=True))

    def upload(self, file, local_directory, logger):
        work = None
        try:
            self.prefetch_metadata(file.uri)
            work = self.queue.claim(file.uri)
            if work is None:
                raise AttachmentError("SOURCE_OPERATION_FAILED")
            attachment = self.resolve_attachment_metadata(work)
            # CDK captures its default staging path at import; use the validated runtime root.
            path, size, digest = download_file(
                self.config.attachment_config, self.transport, attachment, self.staging_root
            )
            return self.build_file_transfer(work, path, size, digest)
        except (AttachmentMetadataError, AttachmentDownloadError) as error:
            try:
                self.record_file_failure(work, error)
            except Exception as persistence_error:
                self.stop_attempt()
                raise build_fatal_error(persistence_error) from None
            # CDK owns the next-file loop and emits its ordinary file error log.
            raise
        except Exception as error:
            self.stop_attempt()
            raise build_fatal_error(error) from None

    def resolve_attachment_metadata(self, work):
        try:
            item = self.resolver.resolve(work)
            return self.adapter.resolve(item, work.file_key)
        except Exception as error:
            raise classify_metadata_error(error) from None

    def build_file_transfer(self, work, path, size, digest):
        record = AttachmentRecordData(attachment_row_id=work.id, processing_token=work.token, bytes=size, sha256=digest)
        reference = AirbyteRecordMessageFileReference(
            staging_file_url=str(Path(path)),
            source_file_relative_path=f"attachments/{work.id}/{work.token}.bin",
            file_size_bytes=size,
        )
        return record, reference

    def record_file_failure(self, work, error):
        if work is None:
            raise build_fatal_error(RuntimeError("File has not been claimed"))
        if self.diagnostics is None:
            raise build_fatal_error(RuntimeError("Attempt diagnostics are not open"))
        event = build_file_error_event(work, error)
        self.queue.fail(work, error)
        self.diagnostics.report_file_error(event)
