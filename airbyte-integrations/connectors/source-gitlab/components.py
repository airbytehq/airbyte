#
# Copyright (c) 2025 Airbyte, Inc., all rights reserved.
#
from dataclasses import dataclass
from typing import Any, Iterable, Mapping, Tuple

from airbyte_cdk.models import FailureType, SyncMode
from airbyte_cdk.sources.declarative.migrations.state_migration import StateMigration
from airbyte_cdk.sources.declarative.partition_routers.substream_partition_router import SubstreamPartitionRouter
from airbyte_cdk.sources.declarative.types import StreamSlice
from airbyte_cdk.sources.declarative.validators import ValidationStrategy
from airbyte_cdk.utils import AirbyteTracedException, is_cloud_environment


@dataclass
class ValidateApiUrl(ValidationStrategy):
    def validate(self, value: Any) -> None:
        url: str = value
        is_valid, scheme, _ = self._parse_url(url=url)
        if not is_valid:
            raise ValueError("Invalid API resource locator.")
        if scheme == "http" and is_cloud_environment():
            raise ValueError("Http scheme is not allowed in this environment. Please use `https` instead.")

    @staticmethod
    def _parse_url(url: str) -> Tuple[bool, str, str]:
        if not "." in url:
            return False, "", ""
        parts = url.split("://")
        if len(parts) > 1:
            scheme, url = parts
        else:
            scheme = "https"
        if scheme not in ("http", "https"):
            return False, "", ""
        parts = url.split("/", 1)
        if len(parts) > 1:
            return False, "", ""
        host, *_ = parts
        return True, scheme, host


@dataclass
class ValidateOAuthApiUrl(ValidationStrategy):
    """Accepts only gitlab.com as the API URL of a connection that signs in with OAuth.

    The OAuth application of the connector is registered on gitlab.com, so a self-hosted instance
    must use a personal access token.
    """

    def validate(self, value: Any) -> None:
        if not isinstance(value, str) or value.lower() not in ("gitlab.com", "https://gitlab.com"):
            raise AirbyteTracedException(
                message="OAuth sign-in is available for gitlab.com only. Use a personal access token for a self-hosted instance.",
                failure_type=FailureType.config_error,
            )


@dataclass
class PipelinesSourcePartitionStateMigration(StateMigration):
    """Re-keys per-project `pipelines` state to the (project, pipeline_source) partitions.

    The `default` partition inherits the old cursor. `parent_pipeline` (child pipelines) was never
    read before, so it gets an explicit cursor at the configured `start_date` to backfill from.

    State saved in global-cursor mode (`use_global_cursor: true`, no per-partition entries) has no
    per-project cursors to re-key and no persisted marker to make a reset idempotent, so it is left
    untouched; those connections need a manual stream reset to backfill child pipelines.
    """

    config: Mapping[str, Any]

    @staticmethod
    def _is_legacy(partition_state: Mapping[str, Any]) -> bool:
        return "pipeline_source" not in (partition_state.get("partition") or {})

    def should_migrate(self, stream_state: Mapping[str, Any]) -> bool:
        return any(self._is_legacy(s) for s in stream_state.get("states", []))

    def migrate(self, stream_state: Mapping[str, Any]) -> Mapping[str, Any]:
        start_cursor = {"updated_at": self.config.get("start_date", "2014-01-01T00:00:00Z")}
        states = []
        for s in stream_state["states"]:
            if not self._is_legacy(s):
                states.append(s)
                continue
            states.append({**s, "partition": {**s["partition"], "pipeline_source": "default"}})
            states.append({"partition": {**s["partition"], "pipeline_source": "parent_pipeline"}, "cursor": start_cursor})
        return {**stream_state, "states": states}


@dataclass
class GroupStreamsPartitionRouter(SubstreamPartitionRouter):
    def stream_slices(self) -> Iterable[StreamSlice]:
        parent_streams = {stream.stream.name: stream.stream for stream in self.parent_stream_configs}
        groups_list = self.config.get("groups_list")
        selected_parent = parent_streams["include_descendant_groups"] if groups_list else parent_streams["groups_list"]

        for partition in selected_parent.generate_partitions():
            for record in partition.read():
                yield StreamSlice(partition={"id": record["id"]}, cursor_slice={})


@dataclass
class ProjectStreamsPartitionRouter(SubstreamPartitionRouter):
    def stream_slices(self) -> Iterable[StreamSlice]:
        parent_stream = self.parent_stream_configs[0].stream
        projects_list = self.config.get("projects_list", [])

        group_project_ids = []
        for partition in parent_stream.generate_partitions():
            for record in partition.read():
                group_project_ids.extend([i["path_with_namespace"] for i in record["projects"]])

        if group_project_ids:
            for project_id in group_project_ids:
                if not projects_list or projects_list and project_id in projects_list:
                    yield StreamSlice(partition={"id": project_id.replace("/", "%2F")}, cursor_slice={})
        else:
            for project_id in projects_list:
                yield StreamSlice(partition={"id": project_id.replace("/", "%2F")}, cursor_slice={})
