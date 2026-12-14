# Copyright (c) 2026 Airbyte, Inc., all rights reserved.

import logging
from collections.abc import Iterator, Mapping
from typing import Any

from source_mixpanel import SourceMixpanel

from airbyte_cdk.models import AirbyteMessage, AirbyteStateMessage, ConfiguredAirbyteCatalog
from airbyte_cdk.test.models import ConnectorTestScenario
from airbyte_cdk.test.standard_tests import SourceTestSuiteBase


class TestAirbyteStandardTests(SourceTestSuiteBase):
    @classmethod
    def create_connector(cls, scenario: ConnectorTestScenario | None) -> SourceMixpanel:
        config = scenario.get_config_dict(connector_root=cls.get_connector_root_dir(), empty_if_missing=True) if scenario else None
        source = SourceMixpanel(catalog=None, config=config, state=None)
        read_without_state = source.read

        def read(
            logger: logging.Logger,
            config: Mapping[str, Any],
            catalog: ConfiguredAirbyteCatalog,
            state: list[AirbyteStateMessage] | None = None,
        ) -> Iterator[AirbyteMessage]:
            if not state:
                return read_without_state(logger, config, catalog, state)
            return SourceMixpanel(catalog=catalog, config=config, state=state).read(logger, config, catalog, state)

        source.read = read
        return source
