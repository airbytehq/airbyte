# Copyright (c) 2026 Airbyte, Inc., all rights reserved.

"""Tests for how connector-tests.yml loads test secrets.

- `secrets-gate` decides whether to load secrets. These tests run its shell script
  with a fake `gh`.
- `hydrate-secrets` is the only job that can request an OIDC token, and it runs no PR
  code. `connector-tests` runs PR code and gets the secrets through a cache entry.
- The script that places the secrets runs with a fake `uv`.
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
TEST_STEPS = JOBS["connector-tests"]["steps"]
PLACE_STEP = next(step for step in TEST_STEPS if step.get("id") == "fetch-secrets")
HANDOFF_PATH = "/tmp/connector-secrets-handoff"
CACHE_KEY = "connector-secrets-${{ github.run_id }}-${{ inputs.connector }}"

FAKE_GH = """#!/usr/bin/env bash
case "$*" in
  *pulls/*/files*) [[ -n "${FAKE_FILES}" ]] && printf '%s\\n' "${FAKE_FILES}" ;;
  *) echo "unexpected gh call: $*" >&2; exit 2 ;;
esac
"""


def write_executable(path: Path, text: str) -> None:
    path.write_text(text)
    path.chmod(0o755)


def run_gate(
    *,
    files: list[str] | None = None,
    connector: str = "source-faker",
    pr: str = "123",
    event: str = "pull_request",
    max_connectors: str = "3",
) -> tuple[subprocess.CompletedProcess, dict[str, str]]:
    with TemporaryDirectory() as tmp:
        tmp_path = Path(tmp)
        write_executable(tmp_path / "gh", FAKE_GH)
        output = tmp_path / "github_output"
        output.write_text("")
        env = {
            "PATH": f"{tmp_path}{os.pathsep}{os.environ['PATH']}",
            "GITHUB_OUTPUT": str(output),
            "GITHUB_REPOSITORY": "airbytehq/airbyte",
            "CONNECTOR": connector,
            "PR_NUMBER": pr,
            "EVENT_NAME": event,
            "MAX_CONNECTORS": max_connectors,
            "FAKE_FILES": "\n".join(files or []),
        }
        result = subprocess.run(["bash", "-c", GATE_STEP["run"]], env=env, capture_output=True, text=True)
        outputs = dict(line.split("=", 1) for line in output.read_text().splitlines() if "=" in line)
        return result, outputs


def connector_files(*names: str) -> list[str]:
    return [f"airbyte-integrations/connectors/{name}/metadata.yaml" for name in names]


# The gate


def test_changed_connector_gets_secrets():
    result, outputs = run_gate(files=connector_files("source-faker") + ["docs/integrations/sources/faker.md"])
    assert result.returncode == 0, result.stdout + result.stderr
    assert outputs == {"hydrate": "true"}


def test_connectors_up_to_the_limit_get_secrets():
    result, outputs = run_gate(files=connector_files("source-faker", "source-a", "source-b"))
    assert result.returncode == 0, result.stdout + result.stderr
    assert outputs == {"hydrate": "true"}


def test_more_connectors_than_the_limit_are_refused():
    result, outputs = run_gate(files=connector_files("source-faker", "source-a", "source-b", "source-c"))
    assert result.returncode != 0
    assert "changes 4 connectors, more than 3" in result.stdout
    assert outputs == {}


def test_files_in_one_connector_count_once():
    files = [f"airbyte-integrations/connectors/source-faker/file-{i}.py" for i in range(10)]
    result, outputs = run_gate(files=files)
    assert result.returncode == 0, result.stdout + result.stderr
    assert outputs == {"hydrate": "true"}


def test_limit_comes_from_the_variable():
    result, _ = run_gate(files=connector_files("source-faker", "source-a"), max_connectors="1")
    assert result.returncode != 0


def test_connector_the_pr_does_not_change_runs_without_secrets():
    # The caller workflow comes from the PR branch, so it can name any connector.
    # Also covers JVM toolchain or CDK changes that fan out to many connectors.
    result, outputs = run_gate(files=connector_files("source-faker"), connector="destination-postgres")
    assert result.returncode == 0, result.stdout + result.stderr
    assert outputs == {"hydrate": "false"}
    assert "run without secrets" in result.stdout


def test_pr_changing_only_the_caller_workflow_gets_no_secrets():
    files = [".github/workflows/connector-ci-checks.yml"]
    result, outputs = run_gate(files=files, connector="source-stripe")
    assert result.returncode == 0, result.stdout + result.stderr
    assert outputs == {"hydrate": "false"}


def test_connector_name_must_match_exactly():
    result, outputs = run_gate(files=connector_files("source-faker-v2"), connector="source-faker")
    assert result.returncode == 0, result.stdout + result.stderr
    assert outputs == {"hydrate": "false"}


@pytest.mark.parametrize("connector", ["../source-faker", "source-faker/../x", "Source-Faker", "faker", "source-"])
def test_invalid_connector_names_are_refused(connector):
    result, _ = run_gate(files=connector_files("source-faker"), connector=connector)
    assert result.returncode != 0


def test_pr_with_3000_files_is_refused():
    files = connector_files("source-faker") + [f"docs/page-{i}.md" for i in range(2999)]
    result, _ = run_gate(files=files)
    assert result.returncode != 0
    assert "3000 or more files" in result.stdout


@pytest.mark.parametrize(("event", "pr"), [("workflow_dispatch", "123"), ("push", ""), ("pull_request", "")])
def test_runs_that_are_not_for_a_pull_request_are_refused(event, pr):
    result, _ = run_gate(files=connector_files("source-faker"), event=event, pr=pr)
    assert result.returncode != 0


def test_limit_that_is_not_a_number_is_refused():
    result, _ = run_gate(files=connector_files("source-faker"), max_connectors="three")
    assert result.returncode != 0


# Placing the secrets


def run_place(tmp_path: Path, *, connector: str = "source-faker", hydrated: bool = True) -> subprocess.CompletedProcess:
    bin_dir = tmp_path / "bin"
    bin_dir.mkdir()
    write_executable(bin_dir / "uv", '#!/usr/bin/env bash\necho "uv $*" >> "${UV_LOG}"\n')
    script = PLACE_STEP["run"].replace(HANDOFF_PATH, str(tmp_path / "handoff"))
    env = {
        "PATH": f"{bin_dir}{os.pathsep}{os.environ['PATH']}",
        "CONNECTOR": connector,
        "GITHUB_WORKSPACE": str(tmp_path / "workspace"),
        "RUNNER_TEMP": str(tmp_path),
        "UV_LOG": str(tmp_path / "uv.log"),
    }
    if hydrated:
        (tmp_path / "handoff").mkdir(exist_ok=True)
        (tmp_path / "handoff" / ".hydrated").write_text("")
    return subprocess.run(["bash", "-c", script], env=env, capture_output=True, text=True)


def make_connector(tmp_path: Path, name: str = "source-faker") -> Path:
    connector_dir = tmp_path / "workspace" / "airbyte-integrations" / "connectors" / name
    connector_dir.mkdir(parents=True)
    return connector_dir.resolve()


def make_handoff(tmp_path: Path, name: str = "source-faker", files: dict[str, str] | None = None) -> None:
    secrets = tmp_path / "handoff" / name / "secrets"
    secrets.mkdir(parents=True)
    for filename, text in (files or {"config.json": '{"api_key": "k"}'}).items():
        (secrets / filename).write_text(text)


def test_secrets_are_masked_then_copied_and_the_handoff_is_removed():
    with TemporaryDirectory() as tmp:
        tmp_path = Path(tmp).resolve()
        connector_dir = make_connector(tmp_path)
        make_handoff(tmp_path, files={"config.json": "{}", "config_oauth.json": "{}", "notes.txt": "x"})
        result = run_place(tmp_path)
        assert result.returncode == 0, result.stdout + result.stderr
        assert sorted(p.name for p in (connector_dir / "secrets").iterdir()) == ["config.json", "config_oauth.json"]
        assert "secrets ci-mask" in (tmp_path / "uv.log").read_text()
        assert not (tmp_path / "handoff").exists()


def test_connector_without_secrets_gets_an_empty_secrets_dir():
    with TemporaryDirectory() as tmp:
        tmp_path = Path(tmp).resolve()
        connector_dir = make_connector(tmp_path)
        (tmp_path / "handoff" / "source-faker").mkdir(parents=True)
        result = run_place(tmp_path)
        assert result.returncode == 0, result.stdout + result.stderr
        assert list((connector_dir / "secrets").iterdir()) == []


def test_unfinished_hydration_is_refused():
    with TemporaryDirectory() as tmp:
        tmp_path = Path(tmp).resolve()
        make_connector(tmp_path)
        make_handoff(tmp_path)
        assert run_place(tmp_path, hydrated=False).returncode != 0


def test_symlinked_secrets_dir_is_refused():
    with TemporaryDirectory() as tmp:
        tmp_path = Path(tmp).resolve()
        connector_dir = make_connector(tmp_path)
        outside = tmp_path / "outside"
        outside.mkdir()
        (connector_dir / "secrets").symlink_to(outside)
        make_handoff(tmp_path)
        assert run_place(tmp_path).returncode != 0
        assert list(outside.iterdir()) == []


def test_symlinked_file_in_secrets_dir_is_refused():
    with TemporaryDirectory() as tmp:
        tmp_path = Path(tmp).resolve()
        connector_dir = make_connector(tmp_path)
        (connector_dir / "secrets").mkdir()
        (connector_dir / "secrets" / "config.json").symlink_to(tmp_path / "outside.json")
        make_handoff(tmp_path)
        assert run_place(tmp_path).returncode != 0
        assert not (tmp_path / "outside.json").exists()


def test_symlinked_connector_dir_is_refused():
    with TemporaryDirectory() as tmp:
        tmp_path = Path(tmp).resolve()
        real = tmp_path / "elsewhere"
        real.mkdir()
        connectors = tmp_path / "workspace" / "airbyte-integrations" / "connectors"
        connectors.mkdir(parents=True)
        (connectors / "source-faker").symlink_to(real)
        make_handoff(tmp_path)
        assert run_place(tmp_path).returncode != 0
        assert not (real / "secrets").exists()


# Job wiring


def uses(step: dict) -> str:
    return step.get("uses", "").split("@")[0]


def test_gate_runs_no_pr_code_and_cannot_mint_tokens():
    gate = JOBS["secrets-gate"]
    assert gate["permissions"] == {"contents": "read"}
    assert not any("uses" in step for step in gate["steps"])


def test_only_the_hydrate_job_can_request_tokens_and_it_runs_no_pr_code():
    hydrate = JOBS["hydrate-secrets"]
    assert hydrate["permissions"] == {"id-token": "write"}
    assert hydrate["environment"] == "Connector Testing"
    assert hydrate["needs"] == ["secrets-gate"]
    assert hydrate["if"] == "needs.secrets-gate.outputs.hydrate == 'true'"
    step_actions = [uses(step) for step in hydrate["steps"]]
    assert "actions/checkout" not in step_actions
    assert not any("poe " in step.get("run", "") for step in hydrate["steps"])
    for name, job in JOBS.items():
        if name != "hydrate-secrets":
            assert "id-token" not in job.get("permissions", {}), name
            assert "environment" not in job, name


def test_hydrate_job_saves_what_the_test_job_restores():
    save = next(step for step in JOBS["hydrate-secrets"]["steps"] if uses(step) == "actions/cache/save")
    restore = next(step for step in TEST_STEPS if uses(step) == "actions/cache/restore")
    assert save["with"] == {"path": HANDOFF_PATH, "key": CACHE_KEY}
    assert restore["with"] == {"path": HANDOFF_PATH, "key": CACHE_KEY, "fail-on-cache-miss": True}
    assert save["uses"].split("@")[1] == restore["uses"].split("@")[1]


def test_test_job_cannot_mint_tokens():
    tests = JOBS["connector-tests"]
    assert tests["permissions"] == {"contents": "read", "checks": "write"}
    assert "environment" not in tests
    assert not any(uses(step) == "google-github-actions/auth" for step in TEST_STEPS)
    assert "secrets fetch" not in WORKFLOW.read_text().split("connector-tests:\n", 1)[1]


def test_secrets_are_placed_before_any_pr_code_runs():
    names = [step.get("id") or step.get("name") for step in TEST_STEPS]
    place = names.index("fetch-secrets")
    checkout = next(i for i, step in enumerate(TEST_STEPS) if uses(step) == "actions/checkout")
    assert checkout < names.index(next(n for n, s in zip(names, TEST_STEPS) if uses(s) == "actions/cache/restore")) < place
    first_pr_code = next(i for i, step in enumerate(TEST_STEPS) if i > checkout and uses(step) not in ("actions/cache/restore", "astral-sh/setup-uv") and step.get("id") != "fetch-secrets")
    assert place < first_pr_code
    assert TEST_STEPS[checkout]["with"]["persist-credentials"] is False


def test_test_job_waits_for_the_gate_and_the_secrets():
    tests = JOBS["connector-tests"]
    assert tests["needs"] == ["secrets-gate", "hydrate-secrets"]
    condition = " ".join(tests["if"].split())
    assert "needs.hydrate-secrets.result == 'success'" in condition
    assert "needs.secrets-gate.outputs.hydrate == 'false'" in condition
    # The gate may only be skipped when no credentials are used or outside this repo.
    assert "(inputs.no-creds || github.repository != 'airbytehq/airbyte')" in condition
    assert tests["env"]["HAS_SECRETS"] == "${{ needs.hydrate-secrets.result == 'success' }}"
