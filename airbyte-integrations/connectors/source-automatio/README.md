# Automatio source

This is a declarative connector built with the [low-code CDK](https://docs.airbyte.com/connector-development/config-based/low-code-cdk-overview).

For user-facing documentation and setup guides, see the connector's page on [docs.airbyte.com](https://docs.airbyte.com/integrations/sources/automatio).

## Development

For local development and testing, see [Developing Connectors Locally](https://docs.airbyte.com/connector-development/local-connector-development).

### Unit tests

`unit_tests/` checks the requests, the partitions, the client-side incremental sync and the error handling against mocked Automatio responses:

```bash
cd unit_tests
poetry install
poetry run pytest
```
