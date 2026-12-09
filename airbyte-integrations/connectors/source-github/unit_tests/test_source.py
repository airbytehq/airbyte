#
# Copyright (c) 2023 Airbyte, Inc., all rights reserved.
#

import logging
import os
from unittest.mock import MagicMock
from urllib.parse import urljoin

import pytest
import responses

from airbyte_cdk.models import AirbyteConnectionStatus, Status, SyncMode
from airbyte_cdk.sources.declarative.interpolation.interpolated_string import InterpolatedString
from airbyte_cdk.sources.declarative.yaml_declarative_source import YamlDeclarativeSource
from airbyte_cdk.test.catalog_builder import CatalogBuilder
from airbyte_cdk.utils.traced_exception import AirbyteTracedException

from .utils import ProbeStream, command_check, make_source, resolve_repositories_and_organizations


def check_source(repo_line: str) -> AirbyteConnectionStatus:
    config = {"access_token": "test_token", "repository": repo_line}
    source = make_source(config=config)
    logger_mock = MagicMock()
    return source.check(logger_mock, config)


def mock_branches(requests_mock, repository: str = "airbytehq/airbyte"):
    """`check` reads `branches` through `CheckStream`, so a happy-path test has to serve the
    repo resolution plus one page of `repos/{repo}/branches`."""
    requests_mock.get(f"https://api.github.com/repos/{repository}/branches", json=[{"name": "main", "commit": {"sha": "abc"}}])


def test_source_extends_yaml_declarative_source():
    source = make_source()
    assert isinstance(source, YamlDeclarativeSource)


@responses.activate
@pytest.mark.parametrize(
    "config, expected",
    (
        (
            {
                "start_date": "2021-08-27T00:00:46Z",
                "access_token": "test_token",
                "repository": "airbyte/test",
            },
            Status.SUCCEEDED,
        ),
        ({"access_token": "test_token", "repository": "airbyte/test"}, Status.SUCCEEDED),
    ),
)
def test_check_start_date(config, expected, rate_limit_mock_response, requests_mock):
    requests_mock.get("https://api.github.com/repos/airbyte/test", json={"full_name": "airbyte/test"})
    mock_branches(requests_mock, "airbyte/test")
    status = make_source(config=config).check(logging.getLogger("airbyte"), config)
    assert status.status == expected


@pytest.mark.parametrize(
    "api_url, deployment_env, expected_message",
    (
        ("github.my.company.org", "CLOUD", "Please enter a full url for `API URL` field starting with `http`"),
        (
            "http://github.my.company.org",
            "CLOUD",
            "HTTP connection is insecure and is not allowed in this environment. Please use `https` instead.",
        ),
        ("http:/github.my.company.org", "NOT_CLOUD", "Please provide a correct API URL."),
        ("https:/github.my.company.org", "CLOUD", "Please provide a correct API URL."),
    ),
)
def test_check_fail_due_to_config_error(api_url, deployment_env, expected_message):
    os.environ["DEPLOYMENT_MODE"] = deployment_env
    config = {"access_token": "test_token", "repository": "airbyte/test", "api_url": api_url}
    status = make_source(config=config).check(logging.getLogger("airbyte"), config)
    assert status.status == Status.FAILED
    assert expected_message in status.message


@pytest.mark.parametrize("api_url", ("https://github.example.com/api/v3", "https://github.example.com/api/v3/"))
def test_api_url_slash_normalization_keeps_python_and_manifest_urls_consistent(api_url):
    """The manifest concatenates after `.rstrip('/')`, while a relative-path join drops the
    last path segment of a GHES base URL lacking a trailing slash (`.../api/v3` +
    `repos/...` -> `.../api/repos/...`). `ConfigNormalization` must normalize the slash so
    both resolve the same base."""
    config = {"access_token": "test_token", "repository": "org/repo", "api_url": api_url}
    source = make_source(config=dict(config))
    config = source._config
    assert config["api_url"] == "https://github.example.com/api/v3/"

    stream = ProbeStream(repositories=["org/repo"], page_size_for_large_streams=10, api_url=config["api_url"])
    joined = urljoin(stream.url_base, stream.path(stream_slice={"repository": "org/repo"}))
    assert joined == "https://github.example.com/api/v3/repos/org/repo/probe_stream"

    manifest_url_base = make_source(config=config).resolved_manifest["definitions"]["requester_base"]["url_base"]
    interpolated = InterpolatedString.create(manifest_url_base, parameters={}).eval(config)
    assert interpolated == "https://github.example.com/api/v3"


@pytest.mark.parametrize(
    ("api_url", "rest_url_base", "graphql_url"),
    [
        pytest.param(None, "https://api.github.com", "https://api.github.com/graphql", id="default"),
        pytest.param("https://api.github.com/", "https://api.github.com", "https://api.github.com/graphql", id="github_com"),
        pytest.param(
            "https://api.octocorp.ghe.com",
            "https://api.octocorp.ghe.com",
            "https://api.octocorp.ghe.com/graphql",
            id="ghe_com_data_residency",
        ),
        pytest.param(
            "https://github.example.com/api/v3",
            "https://github.example.com/api/v3",
            "https://github.example.com/api/graphql",
            id="ghes",
        ),
        pytest.param(
            "https://github.example.com/api/v3/",
            "https://github.example.com/api/v3",
            "https://github.example.com/api/graphql",
            id="ghes_trailing_slash",
        ),
        pytest.param(
            "https://proxy.example.com/github/api/v3",
            "https://proxy.example.com/github/api/v3",
            "https://proxy.example.com/github/api/graphql",
            id="ghes_behind_path_prefix",
        ),
        pytest.param(
            "https://gateway.example.com/api/v3/github",
            "https://gateway.example.com/api/v3/github",
            "https://gateway.example.com/api/v3/github/graphql",
            id="api_v3_not_at_the_end",
        ),
    ],
)
def test_graphql_url_is_derived_from_the_rest_api_url(api_url, rest_url_base, graphql_url):
    """GitHub.com and GHE.com serve GraphQL at `<api_url>/graphql`; GHES serves REST under
    `/api/v3` and GraphQL at `/api/graphql`. Only the GraphQL requester rewrites the URL."""
    config = {"access_token": "test_token", "repositories": ["org/repo"]}
    if api_url is not None:
        config["api_url"] = api_url
    source = make_source(config=dict(config))
    config = source._config
    definitions = source.resolved_manifest["definitions"]

    def evaluate(requester):
        return InterpolatedString.create(definitions[requester]["url_base"], parameters={}).eval(config)

    assert evaluate("requester_base") == rest_url_base
    assert evaluate("repository_scoped_requester") == rest_url_base
    assert urljoin(evaluate("graphql_requester") + "/", definitions["graphql_requester"]["path"]) == graphql_url


@pytest.mark.parametrize(
    "api_url_value",
    (
        pytest.param({}, id="key_absent"),
        pytest.param({"api_url": None}, id="present_but_null"),
        pytest.param({"api_url": ""}, id="empty_string"),
        pytest.param({"api_url": "https://api.github.com"}, id="no_trailing_slash"),
        pytest.param({"api_url": "https://api.github.com/"}, id="already_normalized"),
    ),
)
def test_api_url_default_covers_absent_null_and_empty(api_url_value):
    """A null or empty `api_url` must land on the default rather than reaching `urlparse` as a
    non-string. Null arrives via the API and Terraform, and the spec description tells users to
    "leave it empty to use GitHub", so both are configurations the connector invites."""
    config = make_source(config={"access_token": "test_token", "repository": "org/repo", **api_url_value})._config

    assert config["api_url"] == "https://api.github.com/"


def test_check_connection_repos_only(rate_limit_mock_response, requests_mock):
    requests_mock.get(
        "https://api.github.com/repos/airbytehq/airbyte",
        json={"full_name": "airbytehq/airbyte", "organization": {"login": "airbytehq"}},
    )
    mock_branches(requests_mock)
    status = check_source("airbytehq/airbyte airbytehq/airbyte airbytehq/airbyte")
    assert status.status == Status.SUCCEEDED
    # One quota-status call, one validation call for the deduplicated explicit repo, one
    # branches page read by CheckStream
    assert requests_mock.call_count == 3


def test_check_connection_repos_and_org_repos(rate_limit_mock_response, requests_mock):
    # A real GitHub listing page holds at most `per_page` (100) records. The paginator follows
    # GitHub's `rel="next"` link and stops when the link is absent, which is why these mocked
    # responses — no Link header — are a single page regardless of how many records they hold.
    repos = [{"name": f"name {i}", "full_name": f"full name {i}", "updated_at": "2020-01-01T00:00:00Z"} for i in range(99)]
    requests_mock.get("https://api.github.com/orgs/airbytehq/repos", json=repos)
    requests_mock.get("https://api.github.com/orgs/org/repos", json=repos)

    requests_mock.get("https://api.github.com/repos/airbyte/test", json={"full_name": "airbyte/test"})
    requests_mock.get("https://api.github.com/repos/airbyte/test2", json={"full_name": "airbyte/test2"})
    mock_branches(requests_mock, "airbyte/test")

    status = check_source("airbyte/test airbyte/test2 airbytehq/* org/*")
    assert status.status == Status.SUCCEEDED
    # One quota-status call, two org wildcard expansions, one explicit repo validation
    # (`repository_stats` dedupes), and one branches page for the first resolved repository
    assert requests_mock.call_count == 5


def test_check_connection_org_only(rate_limit_mock_response, requests_mock):
    repos = [{"name": f"name {i}", "full_name": f"airbytehq/repo{i}", "updated_at": "2020-01-01T00:00:00Z"} for i in range(99)]
    requests_mock.get("https://api.github.com/orgs/airbytehq/repos", json=repos)
    mock_branches(requests_mock, "airbytehq/repo0")

    status = check_source("airbytehq/*")
    assert status.status == Status.SUCCEEDED
    # One quota-status call, one request to resolve organization repos, one branches page
    assert requests_mock.call_count == 3


def test_check_no_repositories_resolve_fails(rate_limit_mock_response, requests_mock):
    requests_mock.get("https://api.github.com/repos/airbytehq/nonexistent", status_code=404)
    status = check_source("airbytehq/nonexistent")
    assert status.status == Status.FAILED
    assert "no stream slices were found" in status.message


def test_check_unauthorized_token_fails(rate_limit_mock_response, requests_mock):
    requests_mock.get("https://api.github.com/repos/airbytehq/airbyte", status_code=401)
    status = check_source("airbytehq/airbyte")
    assert status.status == Status.FAILED
    assert "401" in status.message


def test_check_exhausted_quota_fails_fast(requests_mock):
    """With `max_waiting_time: 1` (the `check` config override), an exhausted primary quota
    must raise the rate-limit message rather than sleeping until the reset."""
    requests_mock.get(
        "https://api.github.com/rate_limit",
        json={
            "resources": {
                "core": {"limit": 5000, "used": 5000, "remaining": 0, "reset": 4070908800},
                "graphql": {"limit": 5000, "used": 0, "remaining": 5000, "reset": 4070908800},
            }
        },
    )
    requests_mock.get("https://api.github.com/repos/airbytehq/airbyte", status_code=403)
    status = check_source("airbytehq/airbyte")
    assert status.status == Status.FAILED


@responses.activate
def test_resolve_repositories_and_organizations(requests_mock, rate_limit_mock_response):
    requests_mock.get(
        "https://api.github.com/repos/airbytehq/integration-test",
        json={"full_name": "airbytehq/integration-test", "organization": {"login": "airbytehq"}},
    )
    requests_mock.get(
        "https://api.github.com/orgs/docker/repos",
        json=[
            {"full_name": "docker/docker-py", "owner": {"login": "docker"}},
            {"full_name": "docker/compose", "owner": {"login": "docker"}},
        ],
    )

    config = {"credentials": {"access_token": "test_token"}, "repositories": ["airbytehq/integration-test", "docker/*"]}
    source = make_source(config=config)
    config = source._config
    organisations, repositories = resolve_repositories_and_organizations(source, config)

    assert set(repositories) == {"airbytehq/integration-test", "docker/docker-py", "docker/compose"}
    assert set(organisations) == {"airbytehq", "docker"}


def test_check_config_repository():
    config = {"credentials": {"access_token": "access_token"}, "start_date": "1900-01-01T00:00:00Z"}

    def check_with_fresh_source(check_config):
        # One source per check, mirroring the entrypoint, which builds the source and
        # calls spec() once per process. The manifest `spec:` block's Spec component is only
        # safe for a single generate_spec() call: it converts `advanced_auth.auth_flow_type`
        # from enum to str in place (CDK spec.py:57), so a second call on the same instance
        # raises AttributeError on the now-plain string.
        source = make_source()
        source.check = MagicMock(return_value=True)
        return command_check(source, check_config)

    repos_ok = [
        "airbytehq/airbyte",
        "airbytehq/airbyte-test",
        "airbytehq/airbyte_test",
        "erohmensing/thismonth.rocks",
        "airbytehq/*",
        "airbytehq/.",
        "airbyte_hq/airbyte",
        "airbytehq/123",
        "airbytehq/airbytexgit",
        "airbytehq/a*",
    ]

    repos_fail = [
        "airbytehq",
        "airbytehq/",
        "airbytehq/*/",
        "airbytehq/airbyte.git",
        "airbytehq/airbyte/",
        "airbytehq/air*yte",
        "airbyte*/airbyte",
        "airbytehq/airbyte-test/master-branch",
        "https://github.com/airbytehq/airbyte",
    ]

    config["repositories"] = []
    with pytest.raises(AirbyteTracedException):
        assert check_with_fresh_source(config)
    config["repositories"] = []
    with pytest.raises(AirbyteTracedException):
        assert check_with_fresh_source(config)

    for repos in repos_ok:
        config["repositories"] = [repos]
        assert check_with_fresh_source(config)

    for repos in repos_fail:
        config["repositories"] = [repos]
        with pytest.raises(AirbyteTracedException):
            assert check_with_fresh_source(config)


_CONFIG = {"access_token": "test_token", "repository": "airbyte/test"}


def test_read_and_discover_reject_invalid_api_url():
    config = {"access_token": "t", "repositories": ["org/repo"], "api_url": "github.my.company.org"}
    source = make_source(config=config)

    with pytest.raises(AirbyteTracedException) as e:
        source.discover(logging.getLogger("airbyte"), config)
    assert e.value.message == "Please enter a full url for `API URL` field starting with `http`"

    with pytest.raises(AirbyteTracedException) as e:
        list(
            source.read(
                logging.getLogger("airbyte"),
                config,
                CatalogBuilder().with_stream("workflow_runs", SyncMode.full_refresh).build(),
            )
        )
    assert e.value.message == "Please enter a full url for `API URL` field starting with `http`"


def test_discover_does_not_issue_http(requests_mock):
    catalog = make_source(config=_CONFIG).discover(logging.getLogger("airbyte"), _CONFIG)
    assert len(catalog.streams) > 0
    assert requests_mock.call_count == 0


def test_every_discovered_schema_is_fully_expanded():
    """No `$ref` may survive into a discovered schema.

    The manifest cannot resolve a JSON-Schema `$ref`: a relative one (`user.json`) is left as a
    literal string, and `#/definitions/...` is swallowed by the manifest's own `$ref` resolver.
    Either way the platform receives `"user.json"` where an object belongs and DISCOVER fails.
    The shared schemas are expanded at every use instead, so nothing here may look like a ref.
    """
    source = make_source(config=_CONFIG)
    catalog = source.discover(logging.getLogger("airbyte"), _CONFIG)

    offenders = []
    for stream in catalog.streams:
        stack = [(stream.name, stream.json_schema)]
        while stack:
            path, node = stack.pop()
            if isinstance(node, dict):
                if "$ref" in node:
                    offenders.append(f"{path}.$ref = {node['$ref']!r}")
                stack.extend((f"{path}.{key}", value) for key, value in node.items())
            elif isinstance(node, list):
                stack.extend((f"{path}[{index}]", value) for index, value in enumerate(node))
            elif isinstance(node, str) and node.endswith(".json"):
                offenders.append(f"{path} = {node!r}")
    assert offenders == []
