# Copyright (c) 2026 Airbyte, Inc., all rights reserved.

import os
import subprocess
from pathlib import Path

import pytest
import yaml

WORKFLOWS = Path(__file__).parents[2] / "workflows"
CONNECTOR = "source-faker"


@pytest.fixture
def hydration_steps() -> list[dict]:
    return yaml.safe_load((WORKFLOWS / "connector-tests.yml").read_text())["jobs"]["connector-tests"]["steps"]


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
    subprocess.run(
        ["bash", "-c", '[[ ! -v ACTIONS_ID_TOKEN_REQUEST_URL && ! -v ACTIONS_ID_TOKEN_REQUEST_TOKEN ]]'],
        env={**os.environ, **step_env, "ACTIONS_ID_TOKEN_REQUEST_URL": "fake-url", "ACTIONS_ID_TOKEN_REQUEST_TOKEN": "fake-token"},
        check=True,
    )
