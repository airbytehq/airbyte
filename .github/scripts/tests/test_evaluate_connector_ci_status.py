# Copyright (c) 2026 Airbyte, Inc., all rights reserved.

import json
import os
import re
import subprocess
import sys
from pathlib import Path
from tempfile import TemporaryDirectory

import pytest
import yaml


REPO_ROOT = Path(__file__).parents[3]
WORKFLOW = REPO_ROOT / ".github" / "workflows" / "connector-ci-checks.yml"
JOBS = yaml.safe_load(WORKFLOW.read_text())["jobs"]
BASE_ENV = {
    "GENERATE_MATRIX_RESULT": "success",
    "CONNECTORS_TEST_RESULT": "success",
    "CONNECTORS_LINT_RESULT": "success",
    "CONNECTOR_QA_CHECKS_RESULT": "success",
    "CDK_PRERELEASE_CHECK_RESULT": "success",
    "CONNECTOR_FILES_CHANGED": "true",
    "CONNECTORS_FOUND": "true",
    "TEST_MATRIX_EMPTY": "false",
}
BLOCKING_JOB_RESULTS = [
    "GENERATE_MATRIX_RESULT",
    "CONNECTORS_TEST_RESULT",
    "CONNECTORS_LINT_RESULT",
    "CDK_PRERELEASE_CHECK_RESULT",
]


def step(job: str, step_id: str) -> dict:
    return next(step for step in JOBS[job]["steps"] if step.get("id") == step_id)


EVALUATE_STATUS_STEP = step("connector-ci-checks-summary", "evaluate-status")
EVALUATE_STATUS_SCRIPT = EVALUATE_STATUS_STEP["run"]
DETECT_CDK_PRERELEASE_SCRIPT = step("cdk-prerelease-check", "detect-cdk-prerelease")["run"]
EVALUATE_CDK_PRERELEASE_SCRIPT = step("cdk-prerelease-check", "evaluate-cdk-prerelease")["run"]
EVALUATE_REGISTRY_PINS_SCRIPT = step("registry-pin-check", "evaluate-registry-pins")["run"]
# Jobs evaluated by the 'Evaluate Status' loop, for example "connector-qa-checks".
EVALUATED_JOBS = re.findall(r'"([a-z-]+)=\$\{[A-Z_]+_RESULT:-\}"', EVALUATE_STATUS_SCRIPT)


def run_bash(script: str, env: dict, check: bool = True, cwd: Path | None = None):
    """Run a 'run' block the way GitHub Actions does by default ('bash -e {0}')."""
    with TemporaryDirectory() as directory:
        output_file = Path(directory) / "github-output"
        output_file.touch()
        completed = subprocess.run(
            ["bash", "-e", "-c", script],
            capture_output=True,
            check=check,
            cwd=cwd,
            env={**os.environ, **env, "GITHUB_OUTPUT": str(output_file)},
            text=True,
        )
        return completed, output_file.read_text()


def run_script(**env):
    return run_bash(EVALUATE_STATUS_SCRIPT, {**BASE_ENV, **env})


def run(**env):
    _, output = run_script(**env)
    return output.strip().removeprefix("result=")


def test_all_blocking_jobs_success_with_connectors_found():
    assert run() == "success"


def test_qa_failure_fails_summary():
    assert run(CONNECTOR_QA_CHECKS_RESULT="failure") == "failure"


@pytest.mark.parametrize("job_result", BLOCKING_JOB_RESULTS)
def test_other_blocking_job_failure_fails_summary(job_result):
    assert run(**{job_result: "failure"}) == "failure"


@pytest.mark.parametrize("job_result", BLOCKING_JOB_RESULTS + ["CONNECTOR_QA_CHECKS_RESULT"])
@pytest.mark.parametrize("status", ["skipped", "cancelled"])
def test_blocking_job_skipped_or_cancelled_fails_summary(job_result, status):
    assert run(**{job_result: status}) == "failure"


def test_no_op_matrix_on_non_connector_pr_succeeds():
    assert run(CONNECTOR_FILES_CHANGED="false", CONNECTORS_FOUND="false") == "success"


@pytest.mark.parametrize(
    ("status", "test_matrix_empty", "connector_files_changed", "expected"),
    [
        ("skipped", "true", "false", "success"),
        ("skipped", "true", "true", "failure"),
        ("skipped", "false", "false", "failure"),
        ("cancelled", "true", "false", "failure"),
    ],
)
def test_connector_test_skip_policy(status, test_matrix_empty, connector_files_changed, expected):
    assert (
        run(
            CONNECTORS_TEST_RESULT=status,
            TEST_MATRIX_EMPTY=test_matrix_empty,
            CONNECTOR_FILES_CHANGED=connector_files_changed,
            CONNECTORS_FOUND="false",
        )
        == expected
    )


def test_connector_pr_with_empty_matrix_fails():
    assert run(CONNECTOR_FILES_CHANGED="true", CONNECTORS_FOUND="false") == "failure"


@pytest.mark.parametrize(
    ("jvm", "non_jvm", "expected"),
    [
        ([""], [""], [("", False)]),
        (["source-java"], [""], [("source-java", True)]),
        ([""], ["source-python"], [("source-python", False)]),
        (["source-java"], ["source-python"], [("source-java", True), ("source-python", False)]),
    ],
)
def test_combine_connector_test_matrices(jvm, non_jvm, expected):
    _, output = run_bash(
        step("generate-matrix", "combine-test-matrix")["run"],
        {"JVM_MATRIX": json.dumps({"connector": jvm}), "NON_JVM_MATRIX": json.dumps({"connector": non_jvm})},
    )
    assert json.loads(output.strip().removeprefix("matrix=")) == {
        "include": [{"connector": connector, "needs-jvm": needs_jvm} for connector, needs_jvm in expected]
    }


def test_connector_files_changed_is_false_outside_pull_requests():
    # On the workflow_call path, paths-filter diffs against its own git base, so the
    # empty-matrix guard only applies to pull_request events.
    assert JOBS["generate-matrix"]["outputs"]["connector-files-changed"] == (
        "${{ github.event_name == 'pull_request' && steps.cdk-changes.outputs.connectors || 'false' }}"
    )


def test_qa_failure_emits_error_annotation():
    completed, _ = run_script(CONNECTOR_QA_CHECKS_RESULT="failure")
    assert "::error::Job 'connector-qa-checks' reported 'failure', expected 'success'." in completed.stdout


def test_evaluate_status_script_does_not_interpolate_expressions():
    assert "${{" not in EVALUATE_STATUS_SCRIPT


def test_summary_evaluates_every_job_it_needs():
    # A job in 'needs' but not in the loop is silently ignored, and a job in the
    # loop but not in 'needs' always reports an empty result.
    assert sorted(EVALUATED_JOBS) == sorted(JOBS["connector-ci-checks-summary"]["needs"])


@pytest.mark.parametrize("job", EVALUATED_JOBS)
def test_evaluated_job_result_comes_from_its_own_needs_entry(job):
    variable = re.search(rf'"{job}=\$\{{([A-Z_]+):-\}}"', EVALUATE_STATUS_SCRIPT).group(1)
    assert EVALUATE_STATUS_STEP["env"][variable] == f"${{{{ needs.{job}.result }}}}"


@pytest.mark.parametrize("job", EVALUATED_JOBS)
def test_evaluated_job_is_not_skipped_for_drafts_or_allowed_to_fail(job):
    # A draft guard reports 'skipped', which fails the summary of every draft run, and a
    # job-level 'continue-on-error' reports 'success' for a job whose checks failed.
    assert "draft" not in str(JOBS[job].get("if", ""))
    assert "continue-on-error" not in JOBS[job]


CDK_PRERELEASE_ENV = {
    "CONNECTOR": "source-example",
    "BASE_VERSION": "1.2.3",
    "HEAD_VERSION": "1.2.4",
}


def run_cdk_prerelease_check(**env):
    completed, _ = run_bash(EVALUATE_CDK_PRERELEASE_SCRIPT, {**CDK_PRERELEASE_ENV, **env}, check=False)
    return completed


def test_cdk_prerelease_pin_with_unchanged_version_warns():
    completed = run_cdk_prerelease_check(HEAD_VERSION="1.2.3")
    assert completed.returncode == 0
    assert completed.stdout.startswith(
        "::warning file=airbyte-integrations/connectors/source-example/pyproject.toml,title=Python CDK prerelease pin::"
    )
    assert "does not publish it" in completed.stdout


@pytest.mark.parametrize("head_version", ["1.3.0-rc.1", "1.2.4-dev.1", "1.2.4-hotfix.1"])
def test_cdk_prerelease_pin_with_prerelease_version_warns(head_version):
    completed = run_cdk_prerelease_check(HEAD_VERSION=head_version)
    assert completed.returncode == 0
    assert completed.stdout.startswith("::warning ")
    assert "not a GA version" in completed.stdout


@pytest.mark.parametrize("base_version", ["1.2.3", ""], ids=["version-bump", "new-connector"])
def test_cdk_prerelease_pin_published_to_every_connection_fails(base_version):
    completed = run_cdk_prerelease_check(BASE_VERSION=base_version)
    assert completed.returncode == 1
    assert completed.stdout.startswith(
        "::error file=airbyte-integrations/connectors/source-example/pyproject.toml,title=Python CDK prerelease pin::"
    )
    assert "every connection at once" in completed.stdout


def test_cdk_prerelease_script_does_not_interpolate_expressions():
    assert "${{" not in EVALUATE_CDK_PRERELEASE_SCRIPT


# 'poe' stub for 'Detect Python CDK Prerelease Pin'. 'get-language' answers from
# $CONNECTOR_LANGUAGE, and 'detect-cdk-info' runs the real poe-tasks script against the
# pyproject.toml in the working directory, like the 'detect-cdk-info' poe task does.
POE_STUB = f"""#!/usr/bin/env bash
case "$*" in
  "-qq get-language") echo "${{CONNECTOR_LANGUAGE}}" ;;
  "-qq detect-cdk-info") exec "{sys.executable}" "{REPO_ROOT / "poe-tasks" / "detect-python-cdk.py"}" ;;
  *) echo "unexpected poe arguments: $*" >&2; exit 2 ;;
esac
"""


def detect_cdk_prerelease(pyproject: str | None, language: str = "python"):
    with TemporaryDirectory() as directory:
        bin_dir = Path(directory) / "bin"
        bin_dir.mkdir()
        poe = bin_dir / "poe"
        poe.write_text(POE_STUB)
        poe.chmod(0o755)
        connector_dir = Path(directory) / "source-example"
        connector_dir.mkdir()
        if pyproject is not None:
            (connector_dir / "pyproject.toml").write_text(pyproject)
        completed, output = run_bash(
            DETECT_CDK_PRERELEASE_SCRIPT,
            {"PATH": f"{bin_dir}{os.pathsep}{os.environ['PATH']}", "CONNECTOR_LANGUAGE": language},
            cwd=connector_dir,
        )
        return completed, output.strip()


def cdk_pyproject(dependency: str) -> str:
    return f'[tool.poetry.dependencies]\npython = "^3.10"\nairbyte-cdk = {dependency}\n'


@pytest.mark.parametrize(
    "dependency, pinned",
    [
        ('"^7.0.0"', False),
        ('{ version = "^7.0.0", extras = ["sql"] }', False),
        ('">=6.61.6,<8.0"', False),
        ('"7.1.0.dev2"', True),
        ('"7.1.0rc1"', True),
        ('{ git = "https://github.com/airbytehq/airbyte-python-cdk.git", branch = "main" }', True),
        ('{ path = "../../../../airbyte-python-cdk", develop = true }', True),
        ('"*"', True),
        ('{ extras = ["sql"] }', True),
        ('"latest"', True),
    ],
    ids=["caret", "caret-with-extras", "range", "dev", "rc", "git-ref", "local-path", "wildcard", "unknown-type", "unparsable"],
)
def test_detect_cdk_prerelease_pin(dependency, pinned):
    _, output = detect_cdk_prerelease(cdk_pyproject(dependency))
    assert output == f"pinned={str(pinned).lower()}"


@pytest.mark.parametrize(
    "pyproject",
    [None, '[tool.poetry.dependencies]\npython = "^3.10"\n', "not = [valid toml"],
    ids=["missing-pyproject", "no-cdk-dependency", "unparsable-pyproject"],
)
def test_detect_cdk_prerelease_skips_on_error(pyproject):
    completed, output = detect_cdk_prerelease(pyproject)
    assert output == "pinned=false"
    assert "Skipping CDK prerelease check: " in completed.stdout


@pytest.mark.parametrize("language", ["java", "manifest-only"])
def test_detect_cdk_prerelease_skips_non_python_connectors(language):
    # The pyproject.toml would count as a pin if it were read.
    completed, output = detect_cdk_prerelease(cdk_pyproject('"*"'), language=language)
    assert output == "pinned=false"
    assert "Skipping CDK prerelease check for non-Python connector." in completed.stdout


def test_detect_cdk_prerelease_script_does_not_interpolate_expressions():
    assert "${{" not in DETECT_CDK_PRERELEASE_SCRIPT


# --- 'connectors' path filter of 'Detect Changed Paths' ---

PATHS_FILTER_STEP = step("generate-matrix", "cdk-changes")
CONNECTORS_FILTER = yaml.safe_load(PATHS_FILTER_STEP["with"]["filters"])["connectors"]
GET_MODIFIED_CONNECTORS = (REPO_ROOT / "poe-tasks" / "get-modified-connectors.sh").read_text()


def glob_to_regex(pattern: str) -> re.Pattern:
    """Translate the globs used by the filter, with picomatch's '{dot: true}' semantics."""
    regex, i = "", 0
    while i < len(pattern):
        if pattern.startswith("**/", i):
            regex, i = regex + "(?:.*/)?", i + 3
        elif pattern.startswith("**", i):
            regex, i = regex + ".*", i + 2
        elif pattern[i] == "*":
            regex, i = regex + "[^/]*", i + 1
        elif pattern[i] in "?[]{}()!+@":
            raise ValueError(f"Unsupported glob syntax in {pattern!r}; extend glob_to_regex.")
        else:
            regex, i = regex + re.escape(pattern[i]), i + 1
    return re.compile(regex + r"\Z")


def connectors_filter_matches(filename: str, status: str) -> bool:
    """dorny/paths-filter 'some-with-excludes': a file matches when a rule whose change
    status applies includes it, and no such rule excludes it."""
    included = False
    for rule in CONNECTORS_FILTER:
        statuses, pattern = (None, rule) if isinstance(rule, str) else next(iter(rule.items()))
        if statuses is not None and status not in statuses.split("|"):
            continue
        if pattern.startswith("!"):
            if glob_to_regex(pattern[1:]).match(filename):
                return False
        elif glob_to_regex(pattern).match(filename):
            included = True
    return included


def script_returns_connector(filename: str) -> bool:
    """The ignore and connector-path rules of poe-tasks/get-modified-connectors.sh."""
    patterns_block = re.search(r"^ignore_patterns=\((.*?)^\)", GET_MODIFIED_CONNECTORS, re.M | re.S).group(1)
    ignore = "(" + "|".join(re.findall(r"'([^']*)'", patterns_block)) + ")$"
    connector_path = re.search(r"grep -E '(\^airbyte-integrations/connectors/[^']*)'", GET_MODIFIED_CONNECTORS).group(1)
    return not re.search(f"(/{ignore}|^{ignore})", filename) and bool(re.search(connector_path, filename))


CONNECTORS_FILTER_CASES = [
    ("airbyte-integrations/connectors/source-example/manifest.yaml", True),
    ("airbyte-integrations/connectors/source-example/metadata.yaml", True),
    ("airbyte-integrations/connectors/destination-example/src/main/kotlin/Example.kt", True),
    ("airbyte-integrations/connectors/source-example/.dockerignore", True),
    ("airbyte-integrations/connectors/source-example/docs/README.md", True),
    ("airbyte-integrations/connectors/source-example/poe_tasks.toml", False),
    ("airbyte-integrations/connectors/source-example/unit_tests/poe_tasks.toml", False),
    ("airbyte-integrations/connectors/source-example/.coveragerc", False),
    ("airbyte-integrations/connectors/source-example/README.md", False),
    ("airbyte-integrations/connectors/destination-example/CONTRIBUTING.md", False),
    ("airbyte-integrations/connectors/README.md", False),
    ("airbyte-integrations/connector-templates/source-example/manifest.yaml", False),
    ("docs/integrations/sources/example.md", False),
    ("poe_tasks.toml", False),
]


@pytest.mark.parametrize("filename, expected", CONNECTORS_FILTER_CASES)
@pytest.mark.parametrize("status", ["added", "modified"])
def test_connectors_filter(filename, expected, status):
    assert connectors_filter_matches(filename, status) == expected


@pytest.mark.parametrize("filename, _", CONNECTORS_FILTER_CASES)
def test_connectors_filter_mirrors_get_modified_connectors(filename, _):
    assert connectors_filter_matches(filename, "modified") == script_returns_connector(filename)


def test_connectors_filter_ignores_removed_files():
    # The script skips a connector whose directory was removed, so it returns no connector.
    assert not connectors_filter_matches("airbyte-integrations/connectors/source-example/manifest.yaml", "removed")


def test_connectors_filter_uses_some_with_excludes():
    # With the default 'some' quantifier, every negated pattern matches all other files.
    assert PATHS_FILTER_STEP["with"]["predicate-quantifier"] == "some-with-excludes"


# --- Registry version pin warnings ---

REGISTRY_METADATA_PATH = "airbyte-integrations/connectors/source-foo/metadata.yaml"


def registry_metadata(
    version: str,
    cloud_pin: str | None = None,
    oss_pin: str | None = None,
    description: str = "Example connector",
):
    metadata = f"""data:
  dockerImageTag: {version}
  description: {description}
"""
    if cloud_pin is not None or oss_pin is not None:
        metadata += "  registryOverrides:\n"
        if cloud_pin is not None:
            metadata += f"    cloud:\n      dockerImageTag: {cloud_pin}\n"
        if oss_pin is not None:
            metadata += f"    oss:\n      dockerImageTag: {oss_pin}\n"
    return metadata


def run_registry_pin_check(
    head_metadata: str,
    base_metadata: str | None,
    matrix: str = '{"connector":["source-foo"]}',
):
    with TemporaryDirectory() as directory:
        repo = Path(directory)
        subprocess.run(["git", "init", "--initial-branch=master"], cwd=repo, check=True, capture_output=True)
        subprocess.run(["git", "config", "user.name", "Test"], cwd=repo, check=True)
        subprocess.run(["git", "config", "user.email", "test@example.com"], cwd=repo, check=True)
        metadata_path = repo / REGISTRY_METADATA_PATH
        if base_metadata is None:
            (repo / "README.md").write_text("Base commit\n")
        else:
            metadata_path.parent.mkdir(parents=True)
            metadata_path.write_text(base_metadata)
        subprocess.run(["git", "add", "."], cwd=repo, check=True)
        subprocess.run(["git", "commit", "-m", "base"], cwd=repo, check=True, capture_output=True)
        metadata_path.parent.mkdir(parents=True, exist_ok=True)
        metadata_path.write_text(head_metadata)
        completed, _ = run_bash(
            EVALUATE_REGISTRY_PINS_SCRIPT,
            {"BASE_REF": "master", "CONNECTORS_MATRIX": matrix},
            cwd=repo,
        )
        return completed


def registry_warnings(stdout: str) -> list[str]:
    return [line for line in stdout.splitlines() if line.startswith("::warning ")]


def test_registry_pin_check_warns_when_version_bump_is_held_back_by_cloud_pin():
    completed = run_registry_pin_check(
        registry_metadata("1.0.1", cloud_pin="1.0.0"),
        registry_metadata("1.0.0", cloud_pin="1.0.0"),
    )
    warnings = registry_warnings(completed.stdout)
    assert completed.returncode == 0
    assert len(warnings) == 1
    assert f"file={REGISTRY_METADATA_PATH},line=6,title=Registry version pin (Cloud)::" in warnings[0]
    assert "source-foo 1.0.1 will not reach the Cloud registry" in warnings[0]
    assert "pins it to 1.0.0" in warnings[0]


def test_registry_pin_check_does_not_warn_when_pin_moves_in_lockstep_with_version():
    completed = run_registry_pin_check(
        registry_metadata("1.0.1", cloud_pin="1.0.1"),
        registry_metadata("1.0.0", cloud_pin="1.0.0"),
    )
    assert completed.returncode == 0
    assert registry_warnings(completed.stdout) == []


def test_registry_pin_check_does_not_warn_when_version_bumps_without_a_pin():
    completed = run_registry_pin_check(registry_metadata("1.0.1"), registry_metadata("1.0.0"))
    assert completed.returncode == 0
    assert registry_warnings(completed.stdout) == []


def test_registry_pin_check_warns_when_cloud_pin_is_removed_without_version_bump():
    completed = run_registry_pin_check(
        registry_metadata("1.0.0"),
        registry_metadata("1.0.0", cloud_pin="1.0.0"),
    )
    warnings = registry_warnings(completed.stdout)
    assert completed.returncode == 0
    assert len(warnings) == 1
    assert f"file={REGISTRY_METADATA_PATH},line=2,title=Registry version pin (Cloud)::" in warnings[0]
    assert "removes the pin to 1.0.0" in warnings[0]
    assert "Metadata-only changes do not publish" in warnings[0]


def test_registry_pin_check_warns_when_cloud_pin_is_added_without_version_bump():
    completed = run_registry_pin_check(
        registry_metadata("1.0.0", cloud_pin="0.9.0"),
        registry_metadata("1.0.0"),
    )
    warnings = registry_warnings(completed.stdout)
    assert completed.returncode == 0
    assert len(warnings) == 1
    assert "adds a pin to 0.9.0" in warnings[0]


def test_registry_pin_check_warns_when_oss_pin_changes_without_version_bump():
    completed = run_registry_pin_check(
        registry_metadata("1.0.0", oss_pin="0.9.0"),
        registry_metadata("1.0.0", oss_pin="0.8.0"),
    )
    warnings = registry_warnings(completed.stdout)
    assert completed.returncode == 0
    assert len(warnings) == 1
    assert f"file={REGISTRY_METADATA_PATH},line=6,title=Registry version pin (OSS)::" in warnings[0]
    assert "changes the pin from 0.8.0 to 0.9.0" in warnings[0]


def test_registry_pin_check_ignores_unrelated_metadata_edits():
    completed = run_registry_pin_check(
        registry_metadata("1.0.0", cloud_pin="1.0.0", description="Updated description"),
        registry_metadata("1.0.0", cloud_pin="1.0.0"),
    )
    assert completed.returncode == 0
    assert registry_warnings(completed.stdout) == []


def test_registry_pin_check_warns_for_a_new_connector_with_a_different_cloud_pin():
    completed = run_registry_pin_check(registry_metadata("1.0.0", cloud_pin="0.9.0"), None)
    warnings = registry_warnings(completed.stdout)
    assert completed.returncode == 0
    assert len(warnings) == 1
    assert "source-foo 1.0.0 will not reach the Cloud registry" in warnings[0]


def test_registry_pin_check_ignores_empty_connector_matrix_entry():
    completed = run_registry_pin_check(
        registry_metadata("1.0.0"),
        registry_metadata("1.0.0"),
        matrix='{"connector":[""]}',
    )
    assert completed.returncode == 0
    assert registry_warnings(completed.stdout) == []


def test_registry_pin_check_is_non_blocking_and_not_evaluated_by_summary():
    assert JOBS["registry-pin-check"]["continue-on-error"] is True
    assert "registry-pin-check" not in JOBS["connector-ci-checks-summary"]["needs"]
    assert "registry-pin-check" not in EVALUATED_JOBS
