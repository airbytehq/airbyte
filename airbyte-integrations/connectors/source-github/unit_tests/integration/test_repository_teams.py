# Copyright (c) 2026 Airbyte, Inc., all rights reserved.

import json
from unittest import TestCase

from airbyte_cdk.models import AirbyteStateBlob, SyncMode
from airbyte_cdk.test.catalog_builder import CatalogBuilder
from airbyte_cdk.test.entrypoint_wrapper import read
from airbyte_cdk.test.mock_http import HttpMocker, HttpRequest, HttpResponse
from airbyte_cdk.test.mock_http.response_builder import find_template

from ..utils import make_source
from .config import ConfigBuilder


_CONFIG = ConfigBuilder().with_repositories(["airbytehq/mock-test-0", "airbytehq/mock-test-1"]).build()
_API = "https://api.github.com"


def _create_catalog(sync_mode: SyncMode = SyncMode.full_refresh):
    return CatalogBuilder().with_stream(name="repository_teams", sync_mode=sync_mode).build()


class RepositoryTeamsTest(TestCase):
    """`repository_teams` is partitioned by `repository_partition_router` like the other
    repository-level full-refresh streams."""

    def setUp(self) -> None:
        self.r_mock = HttpMocker()
        self.r_mock.__enter__()
        self.r_mock.get(
            HttpRequest(
                url=f"{_API}/rate_limit",
                query_params={},
                headers={
                    "Accept": "application/vnd.github+json",
                    "X-GitHub-Api-Version": "2022-11-28",
                    "Authorization": "token GITHUB_TEST_TOKEN",
                },
            ),
            HttpResponse(
                json.dumps(
                    {
                        "resources": {
                            "core": {"limit": 5000, "used": 0, "remaining": 5000, "reset": 5070908800},
                            "graphql": {"limit": 5000, "used": 0, "remaining": 5000, "reset": 5070908800},
                        }
                    }
                ),
                200,
            ),
        )
        for repository in _CONFIG.get("repositories"):
            self.r_mock.get(
                HttpRequest(url=f"{_API}/repos/{repository}", query_params={"per_page": 100}),
                HttpResponse(json.dumps({"id": 1, "full_name": repository, "default_branch": "master"}), 200),
            )

    def tearDown(self):
        """Stops and resets HttpMocker instance."""
        self.r_mock.__exit__(None, None, None)

    def test_read_full_refresh_reads_every_repository_partition(self):
        for repository in _CONFIG.get("repositories"):
            self.r_mock.get(
                HttpRequest(url=f"{_API}/repos/{repository}/teams", query_params={"per_page": 100}),
                HttpResponse(json.dumps(find_template("repository_teams", __file__)), 200),
            )

        source = make_source(config=_CONFIG, catalog=_create_catalog())
        actual_messages = read(source, config=_CONFIG, catalog=_create_catalog())

        records = [message.record.data for message in actual_messages.records]
        assert len(records) == 4
        # The same team appears once per repository; `repository` keeps the rows distinct.
        assert sorted((record["repository"], record["id"]) for record in records) == [
            ("airbytehq/mock-test-0", 1),
            ("airbytehq/mock-test-0", 2),
            ("airbytehq/mock-test-1", 1),
            ("airbytehq/mock-test-1", 2),
        ]
        readers = next(record for record in records if record["slug"] == "readers")
        assert readers["permission"] == "pull"
        assert readers["permissions"]["push"] is False

        assert len(actual_messages.state_messages) == 1
        assert actual_messages.state_messages[0].state.stream.stream_state == AirbyteStateBlob({"__ab_no_cursor_state_message": True})

    def test_inaccessible_repository_is_skipped(self):
        """A 404 on one repository skips it (`skip_inaccessible_error_handler`); the others still sync."""
        self.r_mock.get(
            HttpRequest(url=f"{_API}/repos/airbytehq/mock-test-0/teams", query_params={"per_page": 100}),
            HttpResponse(json.dumps({"message": "Not Found"}), 404),
        )
        self.r_mock.get(
            HttpRequest(url=f"{_API}/repos/airbytehq/mock-test-1/teams", query_params={"per_page": 100}),
            HttpResponse(json.dumps(find_template("repository_teams", __file__)), 200),
        )

        source = make_source(config=_CONFIG, catalog=_create_catalog())
        actual_messages = read(source, config=_CONFIG, catalog=_create_catalog())

        assert {message.record.data["repository"] for message in actual_messages.records} == {"airbytehq/mock-test-1"}
        assert len(actual_messages.records) == 2
        assert not actual_messages.errors
