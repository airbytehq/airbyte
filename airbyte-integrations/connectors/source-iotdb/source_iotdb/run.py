# Copyright (c) 2026 Airbyte, Inc., all rights reserved.

from __future__ import annotations

import sys

from airbyte_cdk.entrypoint import launch
from source_iotdb import SourceIotdb


def run() -> None:
    launch(SourceIotdb(), sys.argv[1:])


if __name__ == "__main__":
    run()
