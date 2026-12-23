# Copyright (c) 2026 Airbyte, Inc., all rights reserved.

"""Unit tests for `source-taskade`. They mock the Taskade REST API v1 and need no credentials.

Covered:

- the Bearer token on every request, and `check` on the `workspaces` stream
- the substream chain workspaces > folders > projects > tasks, with the parent id added to each record
- cursor pagination of `tasks` (`limit=1000`, then `after=<nextCursor>` while `hasMore` is true)
- null list items dropped
- 401 as a config error without retries, 403 and 404 on a parent record skipped, 429 retried after `Retry-After`
"""

from pathlib import Path
from urllib.parse import parse_qs, urlparse

import requests_mock

from airbyte_cdk.models import FailureType, Status, SyncMode
from airbyte_cdk.sources.declarative.yaml_declarative_source import YamlDeclarativeSource
from airbyte_cdk.test.catalog_builder import CatalogBuilder
from airbyte_cdk.test.entrypoint_wrapper import EntrypointOutput, read


BASE_URL = "https://www.taskade.com/api/v1"
CONFIG = {"api_key": "tskdp_test_token"}

WORKSPACE_ID = "ws00000000000001"
FOLDER_ID = "fd00000000000001"
PROJECT_ID = "pr00000000000001"


def _manifest_path() -> Path:
    # In CI the connector is copied to this directory. Locally, the manifest is one directory up.
    ci_path = Path("/airbyte/integration_code/source_declarative_manifest")
    if ci_path.exists():
        return ci_path / "manifest.yaml"
    return Path(__file__).parent.parent / "manifest.yaml"


def _source(config: dict = CONFIG) -> YamlDeclarativeSource:
    return YamlDeclarativeSource(path_to_yaml=str(_manifest_path()), catalog=CatalogBuilder().build(), config=config, state=[])


def _read(stream_name: str, config: dict = CONFIG) -> EntrypointOutput:
    catalog = CatalogBuilder().with_stream(stream_name, SyncMode.full_refresh).build()
    return read(_source(config), config, catalog, [])


def _items(*items) -> dict:
    return {"ok": True, "items": list(items)}


def _tasks_page(items: list, next_cursor=None) -> dict:
    return {"ok": True, "items": items, "hasMore": next_cursor is not None, "nextCursor": next_cursor}


def _task(task_id: str, text: str = "Task", parent_id=None, completed: bool = False) -> dict:
    task = {"id": task_id, "text": text, "completed": completed}
    if parent_id is not None:
        task["parentId"] = parent_id
    return task


def _mock_parents(mocker: requests_mock.Mocker) -> None:
    mocker.get(f"{BASE_URL}/workspaces", json=_items({"id": WORKSPACE_ID, "name": "Workspace"}))
    mocker.get(f"{BASE_URL}/workspaces/{WORKSPACE_ID}/folders", json=_items({"id": FOLDER_ID, "name": "Home"}))
    mocker.get(
        f"{BASE_URL}/folders/{FOLDER_ID}/projects",
        json=_items({"id": PROJECT_ID, "name": "Project", "icon": None, "completed": False}),
    )


def _requests_to(mocker: requests_mock.Mocker, path: str) -> list:
    return [request for request in mocker.request_history if request.path.lower() == f"/api/v1{path}".lower()]


def _query(request) -> dict:
    return {key: values[0] for key, values in parse_qs(urlparse(request.url).query).items()}


def test_workspaces_sends_bearer_token():
    with requests_mock.Mocker() as mocker:
        mocker.get(f"{BASE_URL}/workspaces", json=_items({"id": WORKSPACE_ID, "name": "Workspace"}))
        output = _read("workspaces")

    assert [record.record.data for record in output.records] == [{"id": WORKSPACE_ID, "name": "Workspace"}]
    request = mocker.request_history[0]
    assert request.headers["Authorization"] == "Bearer tskdp_test_token"
    assert request.headers["Accept"] == "application/json"


def test_null_items_are_dropped():
    with requests_mock.Mocker() as mocker:
        mocker.get(f"{BASE_URL}/workspaces", json=_items(None, {"id": WORKSPACE_ID, "name": "Workspace"}))
        output = _read("workspaces")

    assert [record.record.data["id"] for record in output.records] == [WORKSPACE_ID]
    assert output.errors == []


def test_check_reads_workspaces():
    with requests_mock.Mocker() as mocker:
        mocker.get(f"{BASE_URL}/workspaces", json=_items({"id": WORKSPACE_ID, "name": "Workspace"}))
        status = _source().check(logger=None, config=CONFIG)

    assert status.status == Status.SUCCEEDED


def test_folders_and_projects_carry_parent_ids():
    with requests_mock.Mocker() as mocker:
        _mock_parents(mocker)
        folders = _read("folders")
        projects = _read("projects")

    assert [record.record.data for record in folders.records] == [{"id": FOLDER_ID, "name": "Home", "workspace_id": WORKSPACE_ID}]
    assert [record.record.data for record in projects.records] == [
        {"id": PROJECT_ID, "name": "Project", "completed": False, "folder_id": FOLDER_ID}
    ]


def test_tasks_follow_next_cursor():
    first_page = _tasks_page([_task("t1", "Project"), _task("t2", parent_id="t1")], next_cursor="t2")
    second_page = _tasks_page([_task("t3", parent_id="t1", completed=True)])
    with requests_mock.Mocker() as mocker:
        _mock_parents(mocker)
        mocker.get(f"{BASE_URL}/projects/{PROJECT_ID}/tasks", [{"json": first_page}, {"json": second_page}])
        output = _read("tasks")

    assert [record.record.data["id"] for record in output.records] == ["t1", "t2", "t3"]
    assert all(record.record.data["project_id"] == PROJECT_ID for record in output.records)
    assert output.records[2].record.data["completed"] is True

    task_requests = _requests_to(mocker, f"/projects/{PROJECT_ID}/tasks")
    assert [_query(request) for request in task_requests] == [{"limit": "1000"}, {"limit": "1000", "after": "t2"}]


def test_tasks_stop_without_next_cursor():
    page = {"ok": True, "items": [_task("t1")], "hasMore": True, "nextCursor": None}
    with requests_mock.Mocker() as mocker:
        _mock_parents(mocker)
        mocker.get(f"{BASE_URL}/projects/{PROJECT_ID}/tasks", json=page)
        output = _read("tasks")

    assert [record.record.data["id"] for record in output.records] == ["t1"]
    assert len(_requests_to(mocker, f"/projects/{PROJECT_ID}/tasks")) == 1


def test_unauthorized_is_a_config_error_without_retries():
    error = {"ok": False, "message": "Unauthorized", "code": "UNAUTHORIZED", "statusMessage": "Unauthorized"}
    with requests_mock.Mocker() as mocker:
        mocker.get(f"{BASE_URL}/workspaces", status_code=401, json=error)
        output = _read("workspaces")

    assert output.records == []
    assert any(message.trace.error.failure_type == FailureType.config_error for message in output.errors)
    assert len(mocker.request_history) == 1


def test_forbidden_or_missing_parent_is_skipped():
    other_folder = "fd00000000000002"
    other_project = "pr00000000000002"
    with requests_mock.Mocker() as mocker:
        mocker.get(f"{BASE_URL}/workspaces", json=_items({"id": WORKSPACE_ID, "name": "Workspace"}))
        mocker.get(
            f"{BASE_URL}/workspaces/{WORKSPACE_ID}/folders",
            json=_items({"id": FOLDER_ID, "name": "Home"}, {"id": other_folder, "name": "Team"}),
        )
        mocker.get(f"{BASE_URL}/folders/{FOLDER_ID}/projects", json=_items({"id": PROJECT_ID, "name": "Project"}, {"id": other_project}))
        mocker.get(
            f"{BASE_URL}/folders/{other_folder}/projects",
            status_code=403,
            json={"ok": False, "message": "Forbidden", "code": "FORBIDDEN", "statusMessage": "Forbidden"},
        )
        mocker.get(f"{BASE_URL}/projects/{PROJECT_ID}/tasks", json=_tasks_page([_task("t1")]))
        mocker.get(
            f"{BASE_URL}/projects/{other_project}/tasks",
            status_code=404,
            json={"ok": False, "message": "Document not found", "code": "NOT_FOUND", "statusMessage": "Not Found"},
        )
        output = _read("tasks")

    assert [(record.record.data["project_id"], record.record.data["id"]) for record in output.records] == [(PROJECT_ID, "t1")]
    assert output.errors == []
    assert len(_requests_to(mocker, f"/folders/{other_folder}/projects")) == 1
    assert len(_requests_to(mocker, f"/projects/{other_project}/tasks")) == 1


def test_rate_limit_waits_on_retry_after():
    # A Taskade 429 carries Retry-After and the RateLimit-* headers.
    limited = {"Retry-After": "1", "RateLimit-Limit": "30", "RateLimit-Remaining": "0", "RateLimit-Reset": "1"}
    error = {"ok": False, "message": "Too Many Requests", "code": "TOO_MANY_REQUESTS", "statusMessage": "Too Many Requests"}
    with requests_mock.Mocker() as mocker:
        mocker.get(
            f"{BASE_URL}/workspaces",
            [
                {"status_code": 429, "headers": limited, "json": error},
                {"json": _items({"id": WORKSPACE_ID, "name": "Workspace"})},
            ],
        )
        output = _read("workspaces")

    assert [record.record.data["id"] for record in output.records] == [WORKSPACE_ID]
    assert len(mocker.request_history) == 2
