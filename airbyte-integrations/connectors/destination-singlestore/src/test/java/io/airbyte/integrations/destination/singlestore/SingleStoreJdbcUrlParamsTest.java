/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */

package io.airbyte.integrations.destination.singlestore;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.fasterxml.jackson.databind.JsonNode;
import io.airbyte.cdk.db.jdbc.JdbcUtils;
import io.airbyte.commons.exceptions.ConfigErrorException;
import io.airbyte.commons.json.Jsons;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class SingleStoreJdbcUrlParamsTest {

  private static final String MESSAGE =
      "The connection settings add a JDBC parameter that is not supported. Remove it from JDBC URL Params, Host or Database.";

  private static JsonNode config(final String jdbcUrlParams) {
    return Jsons.jsonNode(Map.of(
        JdbcUtils.HOST_KEY, "127.0.0.1",
        JdbcUtils.PORT_KEY, 1,
        JdbcUtils.DATABASE_KEY, "db",
        JdbcUtils.USERNAME_KEY, "user",
        JdbcUtils.JDBC_URL_PARAMS_KEY, jdbcUrlParams));
  }

  private static JsonNode config(final String host, final String database) {
    return Jsons.jsonNode(Map.of(
        JdbcUtils.HOST_KEY, host,
        JdbcUtils.PORT_KEY, 1,
        JdbcUtils.DATABASE_KEY, database,
        JdbcUtils.USERNAME_KEY, "user"));
  }

  @ParameterizedTest
  @ValueSource(strings = {
    "trustStore=file:/tmp/truststore",
    "TRUSTSTORE=file:/tmp/truststore",
    "keyStore=file:/tmp/keystore",
    "clientCertificateKeyStoreUrl=file:/tmp/keystore",
    "serverSslCert=/tmp/cert.pem",
    "pipe=name",
    "localSocket=/tmp/socket",
    "socketFactory=com.example.SocketFactory",
    "tlsSocketType=com.example.Tls",
    "credentialType=ENV",
    "consoleLogFilepath=/tmp/log",
    "useCompression=true&localSocket=/tmp/socket"
  })
  void rejectsRestrictedParameter(final String jdbcUrlParams) {
    final ConfigErrorException error =
        assertThrows(ConfigErrorException.class, () -> SingleStoreConnectorFactory.createDataSource(config(jdbcUrlParams)));

    assertEquals(MESSAGE, error.getMessage());
  }

  @ParameterizedTest
  @ValueSource(strings = {
    "connectTimeout=5000",
    "useCompression=true&connectTimeout=5000",
    "allowLocalInfile=true",
    "sslMode=trust"
  })
  void acceptsOtherParameters(final String jdbcUrlParams) {
    assertDoesNotThrow(() -> SingleStoreJdbcUrlParams.rejectRestrictedJdbcUrlParams(jdbcUrlParams));
  }

  @Test
  void acceptsMissingParameters() {
    assertDoesNotThrow(() -> SingleStoreJdbcUrlParams.rejectRestrictedJdbcUrlParams(null));
  }

  @ParameterizedTest
  @ValueSource(strings = {
    "db?credentialType=ENV&_connector_name=ignored",
    "db?TrustStore=file:/tmp/truststore&x=",
    "db/x?localSocket=/tmp/socket&x="
  })
  void rejectsRestrictedParameterAddedByDatabase(final String database) {
    final ConfigErrorException error =
        assertThrows(ConfigErrorException.class, () -> SingleStoreConnectorFactory.createDataSource(config("127.0.0.1", database)));

    assertEquals(MESSAGE, error.getMessage());
  }

  @ParameterizedTest
  @ValueSource(strings = {
    "127.0.0.1/db?credentialType=ENV&x=",
    "127.0.0.1?pipe=name&x="
  })
  void rejectsRestrictedParameterAddedByHost(final String host) {
    final ConfigErrorException error =
        assertThrows(ConfigErrorException.class, () -> SingleStoreConnectorFactory.createDataSource(config(host, "db")));

    assertEquals(MESSAGE, error.getMessage());
  }

  @ParameterizedTest
  @ValueSource(strings = {
    "jdbc:singlestore://127.0.0.1:3306/db?_connector_name=Airbyte Destination Connector",
    "jdbc:singlestore://127.0.0.1:3306/my_db?_connector_name=Airbyte Destination Connector",
    "jdbc:singlestore://127.0.0.1:3306/db"
  })
  void acceptsUrlWithoutRestrictedOptions(final String jdbcUrl) {
    assertDoesNotThrow(() -> SingleStoreJdbcUrlParams.rejectRestrictedUrlOptions(jdbcUrl));
  }

  @Test
  void checkFailsForRestrictedParameter() {
    final ConfigErrorException error =
        assertThrows(ConfigErrorException.class, () -> new SingleStoreDestination().check(config("credentialType=ENV")));

    assertEquals(MESSAGE, error.getMessage());
  }

}
