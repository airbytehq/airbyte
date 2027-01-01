# FileFeed source

This is a manifest-only declarative connector. The whole connector is `manifest.yaml`, which you can also open in the [Connector Builder](https://docs.airbyte.com/connector-development/connector-builder-ui/overview). For details on the underlying YAML format, see the [Low-Code CDK Overview](https://docs.airbyte.com/connector-development/config-based/low-code-cdk-overview).

For user-facing documentation and setup guides, see the connector's page on [docs.airbyte.com](https://docs.airbyte.com/integrations/sources/filefeed).

## Development

For local development and testing, see [Developing Connectors Locally](https://docs.airbyte.com/connector-development/local-connector-development).

### Unit tests

`unit_tests/` pins the paging, the incremental cursors, the error handling and the fields that are never emitted, against mocked FileFeed responses:

```bash
cd unit_tests
poetry install
poetry run pytest
```
