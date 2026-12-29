# Trading Agent Data source

This is a manifest-only connector. For details on the underlying YAML format, see the [Low-Code CDK Overview](https://docs.airbyte.com/connector-development/config-based/low-code-cdk-overview).

For user-facing documentation and setup guides, see the connector's page on [docs.airbyte.com](https://docs.airbyte.com/integrations/sources/trading-agent-data).

## Development

For local development and testing, see [Developing Connectors Locally](https://docs.airbyte.com/connector-development/local-connector-development).

The public API key `demo` reads about 60 sample companies, so `check`, `discover` and `read` run without an account:

```json
{ "api_key": "demo", "company_ids": ["0403091220.BE", "35942894.SK", "10234957.EE", "AAPL"], "lines": ["revenue", "net_income", "equity"] }
```
