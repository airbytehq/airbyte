"""Launch the attachment source through Airbyte's standard CDK entrypoint."""

import sys

from airbyte_cdk import AirbyteEntrypoint, launch

from .source import SourceAttachment


def run():
    args = sys.argv[1:]
    catalog_path = AirbyteEntrypoint.extract_catalog(args)
    config_path = AirbyteEntrypoint.extract_config(args)
    state_path = AirbyteEntrypoint.extract_state(args)
    source = SourceAttachment(
        catalog=SourceAttachment.read_catalog(catalog_path) if catalog_path else None,
        config=SourceAttachment.read_config(config_path) if config_path else None,
        state=SourceAttachment.read_state(state_path) if state_path else None,
    )
    launch(source, args)


if __name__ == "__main__":
    run()
