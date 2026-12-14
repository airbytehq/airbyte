# Copyright (c) 2026 Airbyte, Inc., all rights reserved.

import logging

from airbyte_cdk.sources.declarative.yaml_declarative_source import YamlDeclarativeSource


def test_oauth_code_exchange_labels_its_json_body_as_json(connector_dir, manifest_path, monkeypatch):
    # The platform sends access_token_params as a JSON body. Without this header it labels that body
    # application/x-www-form-urlencoded, and Atlassian's token endpoint rejects the code exchange.
    monkeypatch.syspath_prepend(str(connector_dir))
    source = YamlDeclarativeSource(path_to_yaml=str(manifest_path), config={}, catalog=None, state=None)
    spec = source.spec(logging.getLogger("airbyte"))
    connector_input = spec.advanced_auth.oauth_config_specification.oauth_connector_input_specification

    assert connector_input.access_token_headers == {"Content-Type": "application/json"}
