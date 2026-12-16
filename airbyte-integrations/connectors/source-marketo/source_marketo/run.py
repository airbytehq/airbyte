#
# Copyright (c) 2023 Airbyte, Inc., all rights reserved.
#


import sys

from airbyte_cdk.entrypoint import AirbyteEntrypoint, launch, logger
from airbyte_cdk.exception_handler import init_uncaught_exception_handler
from source_marketo import SourceMarketo


def run():
    init_uncaught_exception_handler(logger)
    args = sys.argv[1:]
    catalog_path = AirbyteEntrypoint.extract_catalog(args)
    config_path = AirbyteEntrypoint.extract_config(args)
    state_path = AirbyteEntrypoint.extract_state(args)
    source = SourceMarketo(
        catalog=SourceMarketo.read_catalog(catalog_path) if catalog_path else None,
        config=SourceMarketo.read_config(config_path) if config_path else None,
        state=SourceMarketo.read_state(state_path) if state_path else None,
    )
    launch(source, args)
