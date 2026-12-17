#
# Copyright (c) 2023 Airbyte, Inc., all rights reserved.
#


import sys

from airbyte_cdk.entrypoint import AirbyteEntrypoint, launch, logger
from airbyte_cdk.exception_handler import init_uncaught_exception_handler
from source_surveymonkey import MigrateAccessTokenToCredentials, SourceSurveymonkey


def run():
    init_uncaught_exception_handler(logger)
    args = sys.argv[1:]
    # Migrate the config file first: the CDK 7 source reads its config when it is created.
    MigrateAccessTokenToCredentials.migrate(args, SourceSurveymonkey)
    catalog_path = AirbyteEntrypoint.extract_catalog(args)
    config_path = AirbyteEntrypoint.extract_config(args)
    state_path = AirbyteEntrypoint.extract_state(args)
    source = SourceSurveymonkey(
        catalog=SourceSurveymonkey.read_catalog(catalog_path) if catalog_path else None,
        config=SourceSurveymonkey.read_config(config_path) if config_path else None,
        state=SourceSurveymonkey.read_state(state_path) if state_path else None,
    )
    launch(source, args)
