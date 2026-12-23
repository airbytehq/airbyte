# Copyright (c) 2026 Airbyte, Inc., all rights reserved.

import subprocess
from pathlib import Path

import pytest


SCRIPT = Path(__file__).parents[1] / "check-action-refs.uv"
SHA = "11983a512817154c80a9db660c1a184be7513ed6"
COMPOSITE = ".github/actions/build/action.yaml"
WORKFLOW = ".github/workflows/build.yml"
LOCKFILE = ".github/workflows/actions.lock"


def write_file(repo: Path, path: str, contents: str) -> None:
    target = repo / path
    target.parent.mkdir(parents=True, exist_ok=True)
    target.write_text(contents)


def git(repo: Path, *args: str) -> None:
    subprocess.run(["git", *args], cwd=repo, check=True, capture_output=True)


@pytest.fixture
def repo(tmp_path: Path) -> Path:
    git(tmp_path, "init", "-q")
    write_file(
        tmp_path,
        COMPOSITE,
        f'runs:\n  using: composite\n  steps:\n    - uses: "anchore/scan-action@{SHA}"\n    - uses: ./local-action\n',
    )
    write_file(
        tmp_path,
        WORKFLOW,
        f"jobs:\n  build:\n    steps:\n      - uses: anchore/scan-action@{SHA}\n",
    )
    write_file(tmp_path, LOCKFILE, f"dependencies:\n  anchore/scan-action@v7.4.3:\n    commit: sha1-{SHA}\n")
    git(tmp_path, "add", COMPOSITE, WORKFLOW, LOCKFILE)
    git(tmp_path, "-c", "user.name=CI", "-c", "user.email=ci@example.com", "commit", "-qm", "Base")
    return tmp_path


def check_refs(repo: Path, *args: str) -> subprocess.CompletedProcess[str]:
    return subprocess.run([SCRIPT, *args], cwd=repo, capture_output=True, text=True)


def test_accepts_existing_workflow_pin_and_new_release_tag(repo: Path) -> None:
    with (repo / WORKFLOW).open("a") as workflow:
        workflow.write("      - uses: actions/checkout@v7.0.1\n")
    result = check_refs(repo, "--base", "HEAD")
    assert result.returncode == 0, result.stderr


def test_accepts_locked_release_tag_in_composite_action(repo: Path) -> None:
    composite = (repo / COMPOSITE).read_text().replace(SHA, "v7.4.3")
    write_file(repo, COMPOSITE, composite)
    result = check_refs(repo, "--base", "HEAD")
    assert result.returncode == 0, result.stderr


@pytest.mark.parametrize("base_args", [(), ("--base", "HEAD")])
def test_rejects_unlocked_release_tag_in_composite_action(repo: Path, base_args: tuple[str, ...]) -> None:
    composite = (repo / COMPOSITE).read_text().replace(SHA, "v7.4.4")
    write_file(repo, COMPOSITE, composite)
    result = check_refs(repo, *base_args)
    assert result.returncode == 1
    assert f"{COMPOSITE}:4: Composite action reference 'anchore/scan-action@v7.4.4' has no commit SHA in actions.lock." in result.stderr


def test_rejects_new_sha_in_composite_action(repo: Path) -> None:
    with (repo / COMPOSITE).open("a") as composite:
        composite.write(f"    - uses: example/action@{SHA}\n")
    result = check_refs(repo, "--base", "HEAD")
    assert result.returncode == 1
    assert f"{COMPOSITE}:6: Action reference 'example/action@{SHA}' uses a commit SHA." in result.stderr


def test_accepts_sha_for_remote_reusable_workflow(repo: Path) -> None:
    with (repo / WORKFLOW).open("a") as workflow:
        workflow.write(f"  new:\n    uses: example/repo/.github/workflows/build.yml@{SHA}\n")
    result = check_refs(repo, "--base", "HEAD")
    assert result.returncode == 0, result.stderr


@pytest.mark.parametrize(
    "job",
    [
        f"  new:\n    steps:\n      - uses: 'example/action@{SHA}'\n",
        f"  new:\n    steps:\n      - uses: >-\n          example/action@{SHA}\n",
    ],
)
def test_rejects_new_workflow_pins(repo: Path, job: str) -> None:
    with (repo / WORKFLOW).open("a") as workflow:
        workflow.write(job)
    result = check_refs(repo, "--base", "HEAD")
    assert result.returncode == 1
    assert f"{WORKFLOW}:" in result.stderr
    assert "uses a commit SHA. Use a release tag and update actions.lock." in result.stderr
