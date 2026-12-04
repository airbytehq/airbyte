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


_REPOSITORY = "airbytehq/mock-test-0"
_CONFIG = ConfigBuilder().with_repositories([_REPOSITORY]).build()
_API = "https://api.github.com"
_PULLS_QUERY = {"per_page": 10, "state": "all", "sort": "updated", "direction": "desc"}


def _create_catalog(sync_mode: SyncMode = SyncMode.full_refresh):
    return CatalogBuilder().with_stream(name="pull_request_files", sync_mode=sync_mode).build()


def _pull_request(number: int, updated_at: str) -> dict:
    return {"id": 1000 + number, "number": number, "updated_at": updated_at, "head": {}, "base": {}}


class PullRequestFilesTest(TestCase):
    """`pull_request_files` is a substream of `pull_requests`: one partition per pull request,
    carrying the repository as an `extra_fields` entry and the pull request number as the
    partition value, both stamped onto every record."""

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
        self.r_mock.get(
            HttpRequest(url=f"{_API}/repos/{_REPOSITORY}", query_params={"per_page": 100}),
            HttpResponse(json.dumps({"id": 1, "full_name": _REPOSITORY, "default_branch": "master"}), 200),
        )

    def tearDown(self):
        """Stops and resets HttpMocker instance."""
        self.r_mock.__exit__(None, None, None)

    def _mock_pull_requests(self, pull_requests):
        self.r_mock.get(
            HttpRequest(url=f"{_API}/repos/{_REPOSITORY}/pulls", query_params=_PULLS_QUERY),
            HttpResponse(json.dumps(pull_requests), 200),
        )

    def test_read_stamps_repository_and_pull_number_on_every_file(self):
        self._mock_pull_requests([_pull_request(2, "2024-01-02T00:00:00Z"), _pull_request(1, "2024-01-01T00:00:00Z")])
        for number in (1, 2):
            self.r_mock.get(
                HttpRequest(url=f"{_API}/repos/{_REPOSITORY}/pulls/{number}/files", query_params={"per_page": 100}),
                HttpResponse(json.dumps(find_template("pull_request_files", __file__)), 200),
            )

        source = make_source(config=_CONFIG, catalog=_create_catalog())
        actual_messages = read(source, config=_CONFIG, catalog=_create_catalog())

        records = [message.record.data for message in actual_messages.records]
        assert len(records) == 4
        assert {record["repository"] for record in records} == {_REPOSITORY}
        assert sorted((record["pull_number"], record["filename"]) for record in records) == [
            (1, "docs/renamed.md"),
            (1, "file1.txt"),
            (2, "docs/renamed.md"),
            (2, "file1.txt"),
        ]
        renamed = next(record for record in records if record["filename"] == "docs/renamed.md")
        assert renamed["previous_filename"] == "docs/original.md"
        assert "patch" not in renamed

        # A full-refresh declarative stream checkpoints once, at the end, with no cursor value.
        assert len(actual_messages.state_messages) == 1
        assert actual_messages.state_messages[0].state.stream.stream_state == AirbyteStateBlob({"__ab_no_cursor_state_message": True})

    def test_read_follows_the_link_header_across_pages(self):
        self._mock_pull_requests([_pull_request(7, "2024-01-01T00:00:00Z")])
        files_url = f"{_API}/repos/{_REPOSITORY}/pulls/7/files"
        self.r_mock.get(
            HttpRequest(url=files_url, query_params={"per_page": 100}),
            HttpResponse(
                json.dumps([{"filename": "page1.py", "status": "modified"}]),
                200,
                headers={"Link": f'<{files_url}?page=2>; rel="next", <{files_url}?page=2>; rel="last"'},
            ),
        )
        self.r_mock.get(
            HttpRequest(url=files_url, query_params={"page": 2, "per_page": 100}),
            HttpResponse(json.dumps([{"filename": "page2.py", "status": "added"}]), 200),
        )

        source = make_source(config=_CONFIG, catalog=_create_catalog())
        actual_messages = read(source, config=_CONFIG, catalog=_create_catalog())

        assert [message.record.data["filename"] for message in actual_messages.records] == ["page1.py", "page2.py"]
        assert all(message.record.data["pull_number"] == 7 for message in actual_messages.records)

    def test_pull_requests_updated_before_start_date_are_not_read(self):
        """The parent is read from `start_date` (2020-05-01) and stops at the first older pull request,
        so no files are requested for it; HttpMocker fails the test on an unmocked request."""
        self._mock_pull_requests([_pull_request(3, "2024-01-01T00:00:00Z"), _pull_request(2, "2019-01-01T00:00:00Z")])
        self.r_mock.get(
            HttpRequest(url=f"{_API}/repos/{_REPOSITORY}/pulls/3/files", query_params={"per_page": 100}),
            HttpResponse(json.dumps([{"filename": "only.py", "status": "modified"}]), 200),
        )

        source = make_source(config=_CONFIG, catalog=_create_catalog())
        actual_messages = read(source, config=_CONFIG, catalog=_create_catalog())

        assert [(message.record.data["pull_number"], message.record.data["filename"]) for message in actual_messages.records] == [
            (3, "only.py")
        ]
