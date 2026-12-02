# Copyright (c) 2026 Airbyte, Inc., all rights reserved.

"""Tests for the connector limit in connector-tests.yml.

Tests that read connector secrets refuse to run for PRs that change more than a few
connectors. These tests run the gate step's own shell script with a fake `gh`.
"""

import os
import subprocess
from pathlib import Path
from tempfile import TemporaryDirectory

import pytest
import yaml


REPO_ROOT = Path(__file__).parents[3]
WORKFLOW = REPO_ROOT / ".github" / "workflows" / "connector-tests.yml"
JOBS = yaml.safe_load(WORKFLOW.read_text())["jobs"]
GATE_STEP = next(step for step in JOBS["secrets-gate"]["steps"] if step.get("id") == "gate")

FAKE_GH = """#!/usr/bin/env bash
# Answers the PR files call the gate makes.
case "$*" in
  *pulls/*/files*) [[ -n "${FAKE_FILES}" ]] && printf '%s\\n' "${FAKE_FILES}" ;;
  *) echo "unexpected gh call: $*" >&2; exit 2 ;;
esac
"""


def run_gate(
    *,
    files: list[str] | None = None,
    pr: str = "123",
    event: str = "pull_request",
    ref: str = "refs/pull/123/merge",
    max_connectors: str = "3",
) -> subprocess.CompletedProcess:
    with TemporaryDirectory() as tmp:
        tmp_path = Path(tmp)
        gh = tmp_path / "gh"
        gh.write_text(FAKE_GH)
        gh.chmod(0o755)
        env = {
            "PATH": f"{tmp_path}{os.pathsep}{os.environ['PATH']}",
            "GITHUB_REPOSITORY": "airbytehq/airbyte",
            "PR_NUMBER": pr,
            "EVENT_NAME": event,
            "GIT_REF": ref,
            "MAX_CONNECTORS": max_connectors,
            "FAKE_FILES": "\n".join(files or []),
        }
        return subprocess.run(["bash", "-c", GATE_STEP["run"]], env=env, capture_output=True, text=True)


def connector_files(*names: str) -> list[str]:
    return [f"airbyte-integrations/connectors/{name}/metadata.yaml" for name in names]


def test_single_connector_pr_is_allowed():
    result = run_gate(files=connector_files("source-faker") + ["docs/integrations/sources/faker.md"])
    assert result.returncode == 0, result.stdout + result.stderr


def test_connectors_up_to_the_limit_are_allowed():
    result = run_gate(files=connector_files("source-faker", "source-a", "source-b"))
    assert result.returncode == 0, result.stdout + result.stderr


def test_more_connectors_than_the_limit_are_refused():
    result = run_gate(files=connector_files("source-faker", "source-a", "source-b", "source-c"))
    assert result.returncode != 0
    assert "changes 4 connectors, more than 3" in result.stdout


def test_files_in_one_connector_count_once():
    files = [f"airbyte-integrations/connectors/source-faker/file-{i}.py" for i in range(10)]
    result = run_gate(files=files)
    assert result.returncode == 0, result.stdout + result.stderr


def test_limit_comes_from_the_variable():
    result = run_gate(files=connector_files("source-faker", "source-a"), max_connectors="1")
    assert result.returncode != 0


def test_pr_without_connector_changes_is_allowed():
    result = run_gate(files=["airbyte-cdk/java/build.gradle"])
    assert result.returncode == 0, result.stdout + result.stderr


def test_pr_with_3000_files_is_refused():
    files = connector_files("source-faker") + [f"docs/page-{i}.md" for i in range(2999)]
    result = run_gate(files=files)
    assert result.returncode != 0
    assert "3000 or more files" in result.stdout


def test_push_to_master_is_allowed():
    result = run_gate(pr="", event="push", ref="refs/heads/master")
    assert result.returncode == 0, result.stdout + result.stderr


@pytest.mark.parametrize(
    ("event", "ref"),
    [("push", "refs/heads/some-branch"), ("workflow_dispatch", "refs/heads/master")],
)
def test_run_without_a_pr_is_refused(event, ref):
    result = run_gate(pr="", event=event, ref=ref)
    assert result.returncode != 0


def test_limit_that_is_not_a_number_is_refused():
    result = run_gate(files=connector_files("source-faker"), max_connectors="three")
    assert result.returncode != 0


def test_gate_runs_no_pr_code_and_cannot_mint_tokens():
    gate = JOBS["secrets-gate"]
    assert gate["permissions"] == {"contents": "read"}
    assert not any("uses" in step for step in gate["steps"]), "the gate must not check out or run actions"


def test_tests_wait_for_the_gate():
    tests = JOBS["connector-tests"]
    assert tests["needs"] == ["secrets-gate"]
    condition = " ".join(tests["if"].split())
    assert "needs.secrets-gate.result == 'success'" in condition
    # The gate may only be skipped when no credentials are used or outside this repo.
    assert "(inputs.no-creds || github.repository != 'airbytehq/airbyte')" in condition
    assert "secrets-approval" not in JOBS
