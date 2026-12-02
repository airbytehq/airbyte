# Copyright (c) 2026 Airbyte, Inc., all rights reserved.

import os
import subprocess
from pathlib import Path

import pytest
import yaml

WORKFLOWS = Path(__file__).parents[2] / "workflows"
CONNECTOR = "source-faker"
HYDRATION_JOBS = [
    ("connector-tests", "connector-tests"),
    ("cdk-source-connector-compatibility-test", "connectors-test"),
    ("cdk-destination-connector-compatibility-test", "connectors-test"),
    ("docker-connector-base-image-tests", "test-java-connector-image-matrix"),
    ("docker-connector-base-image-tests", "test-python-connector-image-matrix"),
    ("docker-connector-base-image-tests", "test-manifest-only-connector-image-matrix"),
]


@pytest.fixture(params=HYDRATION_JOBS, ids=[job if job.startswith("test-") else workflow for workflow, job in HYDRATION_JOBS])
def hydration_job(request: pytest.FixtureRequest) -> dict:
    workflow, job = request.param
    return yaml.safe_load((WORKFLOWS / f"{workflow}.yml").read_text())["jobs"][job]


@pytest.fixture
def hydration_steps(hydration_job: dict) -> list[dict]:
    return hydration_job["steps"]


def test_hydration_uses_workload_identity(hydration_job: dict, hydration_steps: list[dict]) -> None:
    auth_index = next(i for i, step in enumerate(hydration_steps) if step.get("id") == "google-auth")
    auth, fetch, scrub = hydration_steps[auth_index : auth_index + 3]
    assert auth["uses"].startswith("google-github-actions/auth@")
    assert auth["with"]["workload_identity_provider"] == "${{ vars.CONNECTOR_CI_WIF_PROVIDER }}"
    assert auth["with"]["export_environment_variables"] is False
    assert fetch["id"] == "fetch-secrets"
    assert fetch["env"]["GOOGLE_APPLICATION_CREDENTIALS"] == "${{ steps.google-auth.outputs.credentials_file_path }}"
    assert "GCP_GSM_CREDENTIALS" not in hydration_job.get("env", {})
    assert "GCP_GSM_CREDENTIALS" not in fetch["env"]
    assert scrub["env"]["HYDRATION_CREDENTIALS_FILE"] == "${{ steps.google-auth.outputs.credentials_file_path }}"


@pytest.mark.parametrize("connector_type", ["source", "destination"])
def test_cdk_compatibility_hydrates_the_configured_gcp_project(connector_type: str) -> None:
    workflow = yaml.safe_load((WORKFLOWS / f"cdk-{connector_type}-connector-compatibility-test.yml").read_text())
    steps = workflow["jobs"]["connectors-test"]["steps"]
    auth = next(step for step in steps if step.get("id") == "google-auth")
    fetch = next(step for step in steps if step.get("id") == "fetch-secrets")
    assert fetch["env"]["GCP_PROJECT_ID"] == auth["with"]["project_id"] == "${{ secrets.GCP_PROJECT_ID || vars.GCP_PROJECT_ID }}"


@pytest.mark.parametrize("link_location", ["connector", "secrets", "config"])
def test_hydration_refuses_symlinks_in_the_checkout(tmp_path: Path, hydration_steps: list[dict], link_location: str) -> None:
    fetch = next(step for step in hydration_steps if step.get("id") == "fetch-secrets")
    workspace = tmp_path / "checkout"
    connector = workspace / "airbyte-integrations" / "connectors" / CONNECTOR
    secrets = connector / "secrets"
    link = {"connector": connector, "secrets": secrets, "config": secrets / "config.json"}[link_location]
    link.parent.mkdir(parents=True)
    elsewhere = tmp_path / "elsewhere"
    elsewhere.mkdir()
    link.symlink_to(elsewhere)
    result = subprocess.run(
        ["bash", "-c", 'uv() { return 23; };\n' + fetch["run"]],
        env={**os.environ, "MATRIX_CONNECTOR": CONNECTOR, "GITHUB_WORKSPACE": str(workspace), "RUNNER_TEMP": str(tmp_path)},
        check=False,
    )
    assert result.returncode == 1


def test_tests_start_without_hydration_credentials(tmp_path: Path, hydration_steps: list[dict]) -> None:
    scrub = next(step for step in hydration_steps if "HYDRATION_CREDENTIALS_FILE" in step.get("env", {}))
    adc = tmp_path / "credentials.json"
    adc.touch()
    github_env = tmp_path / "github-env"
    subprocess.run(
        ["bash", "-c", scrub["run"]],
        env={**os.environ, "HYDRATION_CREDENTIALS_FILE": str(adc), "GITHUB_ENV": str(github_env), "RUNNER_TEMP": str(tmp_path)},
        check=True,
    )
    assert not adc.exists()
    step_env = dict(line.split("=", 1) for line in github_env.read_text().splitlines())
    assert step_env["GOOGLE_APPLICATION_CREDENTIALS"] == step_env["GOOGLE_GHA_CREDS_PATH"] == ""
    assert step_env["CLOUDSDK_AUTH_CREDENTIAL_FILE_OVERRIDE"] == ""
    assert step_env["CLOUDSDK_PROJECT"] == step_env["CLOUDSDK_CORE_PROJECT"] == ""
    assert step_env["ACTIONS_ID_TOKEN_REQUEST_URL"] == step_env["ACTIONS_ID_TOKEN_REQUEST_TOKEN"] == ""
    subprocess.run(
        ["bash", "-c", '[[ ! -v ACTIONS_ID_TOKEN_REQUEST_URL && ! -v ACTIONS_ID_TOKEN_REQUEST_TOKEN ]]'],
        env={**os.environ, **step_env, "ACTIONS_ID_TOKEN_REQUEST_URL": "fake-url", "ACTIONS_ID_TOKEN_REQUEST_TOKEN": "fake-token"},
        check=True,
    )


@pytest.mark.parametrize("language", ["java", "python", "manifest-only"])
def test_pushed_image_build_context_does_not_contain_hydrated_secrets(tmp_path: Path, language: str) -> None:
    workflow = yaml.safe_load((WORKFLOWS / "docker-connector-base-image-tests.yml").read_text())
    steps = workflow["jobs"][f"test-{language}-connector-image-matrix"]["steps"]
    fetch_index = next(i for i, step in enumerate(steps) if step.get("id") == "fetch-secrets")
    push_index = next(i for i, step in enumerate(steps) if step.get("with", {}).get("push") is True)
    stage_index = next(i for i, step in enumerate(steps) if step.get("name") == "Stage hydrated secrets for container tests")
    assert fetch_index < push_index < stage_index
    assert steps[stage_index + 1]["name"] == "Run container tests"

    workspace = tmp_path / "checkout"
    connector = workspace / "airbyte-integrations" / "connectors" / CONNECTOR
    connector.mkdir(parents=True)
    runner_temp = tmp_path / "runner"
    runner_temp.mkdir()
    github_output = tmp_path / "github-output"
    env = {
        **os.environ,
        "GITHUB_OUTPUT": str(github_output),
        "GITHUB_WORKSPACE": str(workspace),
        "MATRIX_CONNECTOR": CONNECTOR,
        "RUNNER_TEMP": str(runner_temp),
    }
    fake_fetch = 'uv() { local dir="${@: -2:1}/secrets"; mkdir -p -- "$dir"; printf "%s" "{ }" > "$dir/config.json"; };\n'
    subprocess.run(["bash", "-c", fake_fetch + steps[fetch_index]["run"]], env=env, check=True)
    secrets_dir = Path(github_output.read_text().strip().removeprefix("secrets-dir="))
    assert secrets_dir.parent.name == CONNECTOR
    assert secrets_dir.is_relative_to(runner_temp)
    config = connector / "secrets" / "config.json"
    assert not config.exists()

    subprocess.run(
        ["bash", "-c", steps[stage_index]["run"]],
        env={**env, "HYDRATED_SECRETS_DIR": str(secrets_dir)},
        check=True,
    )
    assert config.read_text() == "{ }"
