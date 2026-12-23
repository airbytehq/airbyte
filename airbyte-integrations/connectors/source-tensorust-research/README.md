# Tensorust Research source

A [declarative source](https://docs.airbyte.com/connector-development/config-based/low-code-cdk-overview) for the [Tensorust Public Research API](https://tools.tensorust.com/research-api/openapi.json). See the [connector documentation](https://docs.airbyte.com/integrations/sources/tensorust-research) for setup and sync semantics.

## Development

The unit tests use the Airbyte CDK with mocked HTTP responses. They cover both configuration branches, an empty sample and failures when a feed is unavailable.

```bash
cd unit_tests
poetry install
poetry run pytest
```

The acceptance suite uses a public Instagram username in `integration_tests/config.json`. It does not require credentials. The public feed can be rate limited or unavailable. To try the other source in Connector Builder, import `manifest.yaml` and use the following configuration.

```json
{
  "source": {
    "product": "linkedin-jobs",
    "keywords": "software engineer",
    "location": "United States"
  }
}
```
