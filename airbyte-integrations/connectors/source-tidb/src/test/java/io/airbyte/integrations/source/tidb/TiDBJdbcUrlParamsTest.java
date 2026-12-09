/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */

package io.airbyte.integrations.source.tidb;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.mysql.cj.conf.ConnectionPropertiesTransform;
import io.airbyte.cdk.db.jdbc.JdbcUtils;
import io.airbyte.commons.exceptions.ConfigErrorException;
import io.airbyte.commons.json.Jsons;
import io.airbyte.protocol.models.v0.AirbyteConnectionStatus;
import io.airbyte.protocol.models.v0.AirbyteConnectionStatus.Status;
import java.util.HashMap;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class TiDBJdbcUrlParamsTest {

  private static final String MESSAGE =
      "The connection settings add a JDBC parameter that is not supported. Remove it from JDBC URL Params, Host or Database.";

  private static JsonNode config(final String jdbcUrlParams) {
    return config("127.0.0.1", "db", jdbcUrlParams);
  }

  private static JsonNode config(final String host, final String database, final String jdbcUrlParams) {
    final Map<String, Object> config = new HashMap<>(Map.of(
        JdbcUtils.HOST_KEY, host,
        JdbcUtils.PORT_KEY, 1,
        JdbcUtils.DATABASE_KEY, database,
        JdbcUtils.USERNAME_KEY, "user"));
    if (jdbcUrlParams != null) {
      config.put(JdbcUtils.JDBC_URL_PARAMS_KEY, jdbcUrlParams);
    }
    return Jsons.jsonNode(config);
  }

  @ParameterizedTest
  @ValueSource(strings = {
    "allowLoadLocalInfile=true",
    "allowUrlInLocalInfile=true",
    "trustCertificateKeyStoreUrl=file:/tmp/truststore",
    "socketFactory=com.example.SocketFactory",
    "queryInterceptors=com.example.Interceptor",
    "authenticationFidoCallbackHandler=com.example.Handler",
    "useConfigs=maxPerformance",
    "useUnicode=true&allowLoadLocalInfile=true",
    "allow%4CoadLocalInfile=true",
    " allowLoadLocalInfile =true",
    "allowLoadLocalInfile"
  })
  void rejectsRestrictedParameter(final String jdbcUrlParams) {
    final ConfigErrorException error =
        assertThrows(ConfigErrorException.class, () -> new TiDBSource().toDatabaseConfig(config(jdbcUrlParams)));

    assertEquals(MESSAGE, error.getMessage());
  }

  @ParameterizedTest
  @ValueSource(strings = {
    "db?allowLoadLocalInfile=true&ignored=",
    "db?socketFactory=com.example.SocketFactory#"
  })
  void rejectsRestrictedParameterAddedByDatabase(final String database) {
    final ConfigErrorException error =
        assertThrows(ConfigErrorException.class, () -> new TiDBSource().toDatabaseConfig(config("127.0.0.1", database, null)));

    assertEquals(MESSAGE, error.getMessage());
  }

  @Test
  void rejectsRestrictedParameterInConnectionProperties() {
    final Map<String, Object> config = new HashMap<>(Map.of(
        JdbcUtils.HOST_KEY, "127.0.0.1",
        JdbcUtils.PORT_KEY, 1,
        JdbcUtils.DATABASE_KEY, "db",
        JdbcUtils.USERNAME_KEY, "user",
        JdbcUtils.CONNECTION_PROPERTIES_KEY, "useUnicode=true&allowLoadLocalInfile=true"));

    final ConfigErrorException error =
        assertThrows(ConfigErrorException.class, () -> new TiDBSource().toDatabaseConfig(Jsons.jsonNode(config)));

    assertEquals(MESSAGE, error.getMessage());
  }

  @Test
  void rejectsPropertiesTransformInDatabaseWithoutCreatingIt() {
    RecordingTransform.CREATED.set(false);
    final String database = "db?propertiesTransform=" + RecordingTransform.class.getName() + "&ignored=";

    final ConfigErrorException error =
        assertThrows(ConfigErrorException.class, () -> new TiDBSource().toDatabaseConfig(config("127.0.0.1", database, null)));

    assertEquals(MESSAGE, error.getMessage());
    assertFalse(RecordingTransform.CREATED.get());
  }

  public static class RecordingTransform implements ConnectionPropertiesTransform {

    static final AtomicBoolean CREATED = new AtomicBoolean();

    public RecordingTransform() {
      CREATED.set(true);
    }

    @Override
    public Properties transformProperties(final Properties properties) {
      return properties;
    }

  }

  @Test
  void rejectsRestrictedParameterAddedByHost() {
    final ConfigErrorException error = assertThrows(ConfigErrorException.class,
        () -> new TiDBSource().toDatabaseConfig(config("127.0.0.1/db?allowLoadLocalInfile=true&ignored=", "db", null)));

    assertEquals(MESSAGE, error.getMessage());
  }

  @ParameterizedTest
  @ValueSource(strings = {"db", "my_db", "Db-1"})
  void acceptsDatabaseNames(final String database) {
    final String jdbcUrl = new TiDBSource().toDatabaseConfig(config("127.0.0.1", database, null)).get(JdbcUtils.JDBC_URL_KEY).asText();

    assertEquals("jdbc:mysql://127.0.0.1:1/" + database + "?", jdbcUrl);
  }

  @ParameterizedTest
  @ValueSource(strings = {
    "",
    "useUnicode=true&characterEncoding=utf8",
    "connectTimeout=5000",
    "ALLOWLOADLOCALINFILE=true",
    "unknownParameter=value",
    "useUnicode=true&"
  })
  void acceptsOtherParameters(final String jdbcUrlParams) {
    final String jdbcUrl = new TiDBSource().toDatabaseConfig(config(jdbcUrlParams)).get(JdbcUtils.JDBC_URL_KEY).asText();

    assertTrue(jdbcUrl.startsWith("jdbc:mysql://127.0.0.1:1/db?" + jdbcUrlParams), jdbcUrl);
  }

  @Test
  void acceptsMissingParameters() {
    final String jdbcUrl = new TiDBSource().toDatabaseConfig(config(null)).get(JdbcUtils.JDBC_URL_KEY).asText();

    assertEquals("jdbc:mysql://127.0.0.1:1/db?", jdbcUrl);
  }

  @Test
  void checkFailsForRestrictedParameter() throws Exception {
    final AirbyteConnectionStatus status = new TiDBSource().check(config("allowLoadLocalInfile=true"));

    assertEquals(Status.FAILED, status.getStatus());
    assertTrue(status.getMessage().contains(MESSAGE), status.getMessage());
    assertFalse(status.getMessage().contains("allowLoadLocalInfile"), status.getMessage());
  }

}
