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

  private static final String MESSAGE = "A parameter in JDBC URL Params is not supported. Remove it and try again.";

  private static JsonNode config(final String jdbcUrlParams) {
    return Jsons.jsonNode(Map.of(
        JdbcUtils.HOST_KEY, "127.0.0.1",
        JdbcUtils.PORT_KEY, 1,
        JdbcUtils.DATABASE_KEY, "db",
        JdbcUtils.USERNAME_KEY, "user",
        JdbcUtils.JDBC_URL_PARAMS_KEY, jdbcUrlParams));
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

  @Test
  void checkFailsForRestrictedParameter() {
    final ConfigErrorException error =
        assertThrows(ConfigErrorException.class, () -> new SingleStoreDestination().check(config("credentialType=ENV")));

    assertEquals(MESSAGE, error.getMessage());
  }

}
