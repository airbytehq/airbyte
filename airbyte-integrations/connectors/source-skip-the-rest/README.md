# Skip The Rest source

This is a declarative connector built with the [Connector Builder](https://docs.airbyte.com/connector-development/connector-builder-ui/overview). For details on the underlying YAML format, see the [Low-Code CDK Overview](https://docs.airbyte.com/connector-development/config-based/low-code-cdk-overview).

For user-facing documentation and setup guides, see the connector's page on [docs.airbyte.com](https://docs.airbyte.com/integrations/sources/skip-the-rest).

## Development

For local development and testing, see [Developing Connectors Locally](https://docs.airbyte.com/connector-development/local-connector-development).

The API needs no key, so you can run the connector with this configuration:

```json
{"software": [{"tool": "calendly", "people": 7}, {"tool": "acuity-scheduling", "people": 7}]}
```

### Unit tests

`unit_tests/` runs every stream of the manifest against mocked answers of the API:

```bash
cd unit_tests
poetry install
poetry run pytest
```
