# Copyright (c) 2026 Airbyte, Inc., all rights reserved.

import json
import os
import subprocess
from pathlib import Path

import pytest
import yaml


WORKFLOW = Path(__file__).parents[2] / "workflows/publish_connectors.yml"
TAG = "docker.io/airbyte/source-example:1.2.3"
DIGEST = f"sha256:{'a' * 64}"


def run_step(step_id: str, **env: str) -> subprocess.CompletedProcess[str]:
    steps = yaml.safe_load(WORKFLOW.read_text())["jobs"]["scan_published_images"]["steps"]
    script = next(step["run"] for step in steps if step.get("id") == step_id)
    return subprocess.run(
        ["bash", "-eo", "pipefail", "-c", script],
        env={**os.environ, **env},
        text=True,
        capture_output=True,
    )


@pytest.mark.parametrize(
    ("record", "expected_exit"),
    [
        (None, 0),
        ({"tag": TAG, "digest": DIGEST}, 0),
        ({"tag": TAG, "digest": "sha256:invalid"}, 1),
        ({"tag": TAG.replace("source-example", "source-other"), "digest": DIGEST}, 1),
    ],
)
def test_resolve_image_reference(tmp_path: Path, record: dict[str, str] | None, expected_exit: int) -> None:
    output = tmp_path / "output"
    if record is not None:
        manifest = tmp_path / "published-image" / "published-image.json"
        manifest.parent.mkdir()
        manifest.write_text(json.dumps(record))

    result = run_step("image", RUNNER_TEMP=str(tmp_path), GITHUB_OUTPUT=str(output), CONNECTOR="source-example")

    assert result.returncode == expected_exit
    if record is None or expected_exit:
        assert not output.exists()
    else:
        assert output.read_text().splitlines() == [f"tag={TAG}", f"reference={TAG.split(':')[0]}@{DIGEST}"]


@pytest.mark.parametrize(("scanner_exit", "expected_exit"), [(0, 0), (2, 0), (1, 1)])
def test_scan_only_reports_findings_on_threshold_exit(tmp_path: Path, scanner_exit: int, expected_exit: int) -> None:
    grype = tmp_path / "grype"
    grype.write_text(f'#!/bin/bash\nprintf "%s\\n" "$@"\nexit {scanner_exit}\n')
    grype.chmod(0o755)
    output = tmp_path / "output"

    result = run_step(
        "scan",
        GRYPE=str(grype),
        GITHUB_OUTPUT=str(output),
        SCAN_SEVERITY_CUTOFF="high",
        IMAGE_REFERENCE=f"docker.io/airbyte/source-example@{DIGEST}",
    )

    assert result.returncode == expected_exit
    assert f"registry:docker.io/airbyte/source-example@{DIGEST}" in result.stdout
    if scanner_exit == 2:
        assert output.read_text() == "findings=true\n"
    else:
        assert not output.exists()
