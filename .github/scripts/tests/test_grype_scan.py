# Copyright (c) 2026 Airbyte, Inc., all rights reserved.

import os
import subprocess
from pathlib import Path

import pytest
import yaml


ACTION = Path(__file__).parents[2] / "actions/grype-scan/action.yml"


@pytest.fixture
def steps() -> list[dict[str, str]]:
    return yaml.safe_load(ACTION.read_text())["runs"]["steps"]


def run_step(script: str, **env: str) -> subprocess.CompletedProcess[str]:
    return subprocess.run(
        ["bash", "-eo", "pipefail", "-c", script],
        env={**os.environ, **env},
        text=True,
        capture_output=True,
    )


def test_checksum_mismatch_prevents_extraction(steps: list[dict[str, str]], tmp_path: Path) -> None:
    curl = tmp_path / "curl"
    curl.write_text('#!/bin/bash\nwhile [[ "$1" != --output ]]; do shift; done\nprintf tampered > "$2"\n')
    curl.chmod(0o755)
    tar = tmp_path / "tar"
    tar.write_text('#!/bin/bash\necho "unexpected extraction"\n')
    tar.chmod(0o755)
    output = tmp_path / "output"

    result = run_step(
        steps[0]["run"],
        PATH=f"{tmp_path}{os.pathsep}{os.environ['PATH']}",
        RUNNER_OS="Linux",
        RUNNER_ARCH="X64",
        RUNNER_TEMP=str(tmp_path),
        GITHUB_OUTPUT=str(output),
    )

    assert result.returncode == 1
    assert "FAILED" in result.stdout
    assert "unexpected extraction" not in result.stdout
    assert not output.exists()


@pytest.mark.parametrize(
    ("fail_build", "grype_exit", "expected_exit"),
    [("false", 0, 0), ("false", 2, 0), ("true", 2, 2), ("false", 1, 1)],
)
def test_scan_exit_status(steps: list[dict[str, str]], tmp_path: Path, fail_build: str, grype_exit: int, expected_exit: int) -> None:
    grype = tmp_path / "grype"
    grype.write_text(f'#!/bin/bash\nprintf "%s\\n" "$@"\nexit {grype_exit}\n')
    grype.chmod(0o755)

    result = run_step(
        steps[1]["run"],
        GRYPE=str(grype),
        IMAGE="example/image:tag",
        SEVERITY_CUTOFF="high",
        FAIL_BUILD=fail_build,
    )

    assert result.returncode == expected_exit
    assert result.stdout.splitlines()[:6] == ["--output", "table", "--fail-on", "high", "--", "example/image:tag"]
    assert ("::warning::" in result.stdout) == (grype_exit == 2 and not expected_exit)
