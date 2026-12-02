# Copyright (c) 2026 Airbyte, Inc., all rights reserved.

"""Tests for the approval gate in connector-tests.yml.

The gate decides whether a maintainer must approve a run before it reads connector
test secrets. These tests run the gate step's own shell script with a fake `gh`.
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
# Answers the two API calls the gate makes.
case "$*" in
  *environments/*) echo "${FAKE_REVIEWERS}" ;;
  *pulls/*/files*) [[ -n "${FAKE_FILES}" ]] && printf '%s\\n' "${FAKE_FILES}" ;;
  *) echo "unexpected gh call: $*" >&2; exit 2 ;;
esac
"""


def run_gate(
    *,
    files: list[str] | None = None,
    connector: str = "source-faker",
    pr: str = "123",
    event: str = "pull_request",
    ref: str = "refs/pull/123/merge",
    max_connectors: str = "3",
    reviewers: str = "2",
) -> tuple[subprocess.CompletedProcess, dict[str, str]]:
    with TemporaryDirectory() as tmp:
        tmp_path = Path(tmp)
        gh = tmp_path / "gh"
        gh.write_text(FAKE_GH)
        gh.chmod(0o755)
        output = tmp_path / "github_output"
        output.write_text("")
        env = {
            "PATH": f"{tmp_path}{os.pathsep}{os.environ['PATH']}",
            "GITHUB_OUTPUT": str(output),
            "GITHUB_REPOSITORY": "airbytehq/airbyte",
            "CONNECTOR": connector,
            "PR_NUMBER": pr,
            "EVENT_NAME": event,
            "GIT_REF": ref,
            "MAX_CONNECTORS": max_connectors,
            "APPROVAL_ENVIRONMENT": "ci-secrets-approval",
            "FAKE_REVIEWERS": reviewers,
            "FAKE_FILES": "\n".join(files or []),
        }
        result = subprocess.run(
            ["bash", "-c", GATE_STEP["run"]],
            env=env,
            capture_output=True,
            text=True,
        )
        outputs = dict(line.split("=", 1) for line in output.read_text().splitlines() if "=" in line)
        return result, outputs


def connector_files(*names: str) -> list[str]:
    return [f"airbyte-integrations/connectors/{name}/metadata.yaml" for name in names]


def test_single_connector_pr_needs_no_approval():
    result, outputs = run_gate(files=connector_files("source-faker") + ["docs/integrations/sources/faker.md"])
    assert result.returncode == 0, result.stderr
    assert outputs["needs-approval"] == "false"


def test_connectors_up_to_the_limit_need_no_approval():
    result, outputs = run_gate(files=connector_files("source-faker", "source-a", "source-b"))
    assert result.returncode == 0, result.stderr
    assert outputs["needs-approval"] == "false"


def test_more_connectors_than_the_limit_need_approval():
    result, outputs = run_gate(files=connector_files("source-faker", "source-a", "source-b", "source-c"))
    assert result.returncode == 0, result.stderr
    assert outputs["needs-approval"] == "true"
    assert "4 connectors, more than 3" in outputs["reason"]


def test_limit_comes_from_the_variable():
    result, outputs = run_gate(files=connector_files("source-faker", "source-a"), max_connectors="1")
    assert result.returncode == 0, result.stderr
    assert outputs["needs-approval"] == "true"


def test_connector_not_changed_by_the_pr_needs_approval():
    # For example, a JVM toolchain or local CDK change that fans out to many connectors.
    result, outputs = run_gate(files=["airbyte-cdk/java/build.gradle"], connector="destination-postgres")
    assert result.returncode == 0, result.stderr
    assert outputs["needs-approval"] == "true"
    assert "doesn't change destination-postgres" in outputs["reason"]


def test_connector_name_must_match_exactly():
    result, outputs = run_gate(files=connector_files("source-faker-v2"), connector="source-faker")
    assert result.returncode == 0, result.stderr
    assert outputs["needs-approval"] == "true"


def test_renamed_connector_counts_both_names():
    files = connector_files("source-faker", "source-a", "source-b") + ["airbyte-integrations/connectors/source-old/README.md"]
    result, outputs = run_gate(files=files)
    assert result.returncode == 0, result.stderr
    assert outputs["needs-approval"] == "true"


def test_pr_with_3000_files_needs_approval():
    files = connector_files("source-faker") + [f"docs/page-{i}.md" for i in range(2999)]
    result, outputs = run_gate(files=files)
    assert result.returncode == 0, result.stderr
    assert outputs["needs-approval"] == "true"


def test_push_to_master_needs_no_approval():
    result, outputs = run_gate(pr="", event="push", ref="refs/heads/master")
    assert result.returncode == 0, result.stderr
    assert outputs["needs-approval"] == "false"


@pytest.mark.parametrize(
    ("event", "ref"),
    [("push", "refs/heads/some-branch"), ("workflow_dispatch", "refs/heads/master")],
)
def test_run_without_a_pr_needs_approval(event, ref):
    result, outputs = run_gate(pr="", event=event, ref=ref)
    assert result.returncode == 0, result.stderr
    assert outputs["needs-approval"] == "true"


def test_fails_when_the_approval_environment_has_no_reviewers():
    result, outputs = run_gate(files=connector_files("source-faker"), reviewers="0")
    assert result.returncode != 0
    assert "no required reviewers" in result.stdout
    assert "needs-approval" not in outputs


def test_fails_when_the_limit_is_not_a_number():
    result, _ = run_gate(files=connector_files("source-faker"), max_connectors="three")
    assert result.returncode != 0


def test_gate_runs_no_pr_code_and_cannot_mint_tokens():
    gate = JOBS["secrets-gate"]
    assert gate["permissions"] == {"contents": "read"}
    assert not any("uses" in step for step in gate["steps"]), "the gate must not check out or run actions"
    assert JOBS["secrets-approval"]["permissions"] == {}
    assert JOBS["secrets-approval"]["environment"] == "ci-secrets-approval"


def test_tests_wait_for_the_gate_and_the_approval():
    tests = JOBS["connector-tests"]
    assert tests["needs"] == ["secrets-gate", "secrets-approval"]
    condition = " ".join(tests["if"].split())
    assert "needs.secrets-gate.result == 'success'" in condition
    assert "needs.secrets-approval.result == 'success'" in condition
    assert "needs.secrets-gate.outputs.needs-approval == 'false'" in condition
    # The gate may only be skipped when no credentials are used or outside this repo.
    assert "(inputs.no-creds || github.repository != 'airbytehq/airbyte')" in condition
