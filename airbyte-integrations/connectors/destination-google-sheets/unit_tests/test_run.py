#
# Copyright (c) 2026 Airbyte, Inc., all rights reserved.
#

import runpy
from pathlib import Path
from unittest.mock import patch

from destination_google_sheets.run import run


def test_package_entrypoint_forwards_arguments():
    with patch("sys.argv", ["destination-google-sheets", "spec"]):
        with patch("destination_google_sheets.run.DestinationGoogleSheets") as destination:
            run()
    destination.return_value.run.assert_called_once_with(["spec"])


def test_main_uses_package_entrypoint():
    with patch("destination_google_sheets.run.run") as entrypoint:
        runpy.run_path(str(Path(__file__).parents[1] / "main.py"), run_name="__main__")
    entrypoint.assert_called_once_with()
