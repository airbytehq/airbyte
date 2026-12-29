# Apache IoTDB Source Connector

This connector reads Apache IoTDB 2.0.x Table-model databases into Airbyte. Each table in the configured database is exposed as an Airbyte stream.

For user documentation, see [docs.airbyte.com](https://docs.airbyte.com/integrations/sources/iotdb).

## Development

See the shared [Python connector development guide](../_shared/README-python-connectors.md) for environment setup, testing, and release tasks.

The connector-specific integration tests use the official `apache-iotdb` Python client. They require a running IoTDB instance and a `secrets/config.json` file pointing to a test database:

```bash
poetry run python integration_tests/setup_test_data.py
poetry run pytest
```

The setup script drops and recreates the acceptance fixture table `sensor_reading`, so point `secrets/config.json` at a dedicated test database.
