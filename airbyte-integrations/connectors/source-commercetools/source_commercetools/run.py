#
# Copyright (c) 2023 Airbyte, Inc., all rights reserved.
#


import sys

from source_commercetools import SourceCommercetools

from airbyte_cdk.entrypoint import AirbyteEntrypoint, launch


def run() -> None:
    args = sys.argv[1:]
    parsed_args = AirbyteEntrypoint.parse_args(args)
    config_path = getattr(parsed_args, "config", None)
    catalog_path = getattr(parsed_args, "catalog", None)
    state_path = getattr(parsed_args, "state", None)
    source = SourceCommercetools(
        config=SourceCommercetools.read_config(config_path) if config_path else None,
        catalog=SourceCommercetools.read_catalog(catalog_path) if catalog_path else None,
        state=SourceCommercetools.read_state(state_path) if state_path else None,
    )
    launch(source, args)
