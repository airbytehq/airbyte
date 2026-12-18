/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */

package io.airbyte.integrations.source.clickhouse;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.zaxxer.hikari.HikariDataSource;
import io.airbyte.cdk.db.jdbc.JdbcUtils;
import io.airbyte.commons.exceptions.ConfigErrorException;
import io.airbyte.commons.json.Jsons;
import java.util.Map;
import java.util.Properties;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class ClickHouseSourceConnectionSettingsTest {

  private static final String VALUE = "valueThatMustNotBeEchoed";

  private static ObjectNode config() {
    return (ObjectNode) Jsons.deserialize("""
                                          {"host": "localhost", "port": 8123, "database": "default", "username": "default", "password": "pwd"}
                                          """);
  }

  private static String jdbcUrl(final JsonNode config) {
    return new ClickHouseSource().toDatabaseConfig(config).get(JdbcUtils.JDBC_URL_KEY).asText();
  }

  private static void assertConfigError(final String expectedMessage, final JsonNode config) {
    final ConfigErrorException error = assertThrows(ConfigErrorException.class, () -> new ClickHouseSource().toDatabaseConfig(config));
    assertEquals(expectedMessage, error.getMessage());
  }

  @Test
  void buildsTheSameUrlAsBeforeForAConfigThatPasses() {
    assertEquals("jdbc:clickhouse:https://localhost:8123/default?sslmode=none", jdbcUrl(config()));
    assertEquals("jdbc:clickhouse:http://localhost:8123/default", jdbcUrl(config().put("ssl", false)));
    assertEquals("jdbc:clickhouse:https://localhost:8123/default?sslmode=none&socket_timeout=300000&compress=0",
        jdbcUrl(config().put("jdbc_url_params", "socket_timeout=300000&compress=0")));
    assertEquals("jdbc:clickhouse:http://localhost:8123/default?socket_timeout=300000",
        jdbcUrl(config().put("ssl", false).put("jdbc_url_params", "socket_timeout=300000")));
  }

  @ParameterizedTest
  @ValueSource(strings = {"localhost", "abc123.eu-west-1.aws.clickhouse.cloud", "DB-1.example.com", "my_host", "db.example.com.", "10.0.0.5",
    "[2001:db8::1]", "[::1]"})
  void acceptsHostNamesAndAddresses(final String host) {
    assertEquals("jdbc:clickhouse:https://" + host + ":8123/default?sslmode=none", jdbcUrl(config().put("host", host)));
  }

  @ParameterizedTest
  @ValueSource(strings = {"", " ", "a/b", "a?b", "a#b", "a&b", "a=b", "a@b", "a b", "a\tb", "a:b", "user:pw@host", "-a", "a..", ".", "[::1%0/x?y=z]",
    "[fe80::1%eth0]", "2001:db8::1", "[::1",
    "[localhost]",
    "[2001:db8::zz]", "a/b?c=d#"})
  void rejectsHostsThatAreNotOneNameOrAddress(final String host) {
    assertConfigError(ClickHouseConnectionValidation.HOST_MESSAGE, config().put("host", host));
  }

  @ParameterizedTest
  @ValueSource(strings = {"default", "my_db", "my-db", "Db.1", "bd_données", ""})
  void acceptsDatabaseNames(final String database) {
    assertEquals("jdbc:clickhouse:https://localhost:8123/" + database + "?sslmode=none", jdbcUrl(config().put("database", database)));
  }

  @ParameterizedTest
  @ValueSource(strings = {"a/b", "a?b", "a#b", "a&b", "a%2Fb", "a\\b", "a b", "a\nb", "x?custom_http_headers=k=v&y"})
  void rejectsDatabaseNamesWithUrlCharacters(final String database) {
    assertConfigError(ClickHouseConnectionValidation.DATABASE_MESSAGE, config().put("database", database));
  }

  @ParameterizedTest
  @ValueSource(strings = {
    "socket_timeout=300000",
    "SOCKET_TIMEOUT=300000",
    "socket_timeout=300000&",
    "ssl=true&sslmode=none",
    "compress=0&decompress=0",
    "max_block_size=1000&max_threads=2&max_memory_usage=10000000000&max_execution_time=600",
    "max_bytes_before_external_sort=1&max_bytes_before_external_group_by=1",
    "max_bytes_ratio_before_external_sort=0.5&max_bytes_ratio_before_external_group_by=0.5",
    "preferred_block_size_bytes=1&socket_keepalive=true&connect_timeout=10000&connection_timeout=10000",
    "tls_config=name&read_only=1&logintimeout=10&jdbc_ignore_unsupported_values=true&http_connection_provider=HTTP_CLIENT",
    "use_time_zone=Europe/Paris"
  })
  void acceptsListedJdbcUrlParams(final String jdbcUrlParams) {
    assertDoesNotThrow(() -> new ClickHouseSource().toDatabaseConfig(config().put("jdbc_url_params", jdbcUrlParams)));
  }

  @Test
  void acceptsEveryListedName() {
    for (final String name : ClickHouseConnectionValidation.ALLOWED_JDBC_URL_PARAMS) {
      assertDoesNotThrow(() -> ClickHouseConnectionValidation.jdbcUrlParams(name + "=1"), name);
    }
  }

  @ParameterizedTest
  @ValueSource(strings = {
    "sslrootcert",
    "sslcert",
    "sslkey",
    "custom_http_headers",
    "custom_http_params",
    "typeMappings",
    "wrapperObject",
    "web_context",
    "http_server_default_response",
    "session_id",
    "client_name",
    "database",
    "user",
    "password",
    "host",
    "port",
    "protocol",
    "cluster",
    "auto_discovery",
    "srv_resolve",
    "createDatabaseIfNotExist",
    "anyOtherName",
    " socket_timeout"
  })
  void rejectsNamesOutsideTheList(final String name) {
    assertConfigError(ClickHouseConnectionValidation.JDBC_URL_PARAMS_NAME_MESSAGE, config().put("jdbc_url_params", name + "=" + VALUE));
    assertConfigError(ClickHouseConnectionValidation.JDBC_URL_PARAMS_NAME_MESSAGE,
        config().put("jdbc_url_params", "socket_timeout=1&" + name + "=" + VALUE));
  }

  @ParameterizedTest
  @ValueSource(strings = {
    "socket_timeout",
    "socket_timeout=",
    "=" + VALUE,
    "socket_timeout=1=",
    "socket_timeout=1=" + VALUE,
    "socket_timeout=1&&compress=0",
    "&socket_timeout=1",
    "socket_timeout=1#" + VALUE,
    "socket_timeout=1?sslrootcert=" + VALUE,
    "socket_timeout=1 2",
    "socket_timeout=a\\b",
    " "
  })
  void rejectsPairsThatAreNotNameAndValue(final String jdbcUrlParams) {
    assertConfigError(ClickHouseConnectionValidation.JDBC_URL_PARAMS_FORMAT_MESSAGE, config().put("jdbc_url_params", jdbcUrlParams));
  }

  @Test
  void listedJdbcUrlParamsReachTheDataSource() throws Exception {
    final TestSource source = new TestSource();
    source.createDatabase(config().put("jdbc_url_params", "socket_timeout=300000&compress=0"));
    assertEquals(Map.of("socket_timeout", "300000", "compress", "0"), source.dataSourceProperties());
  }

  @Test
  void aNameOutsideTheListStopsBeforeTheDataSourceIsBuilt() {
    final TestSource source = new TestSource();
    assertThrows(ConfigErrorException.class, () -> source.createDatabase(config().put("jdbc_url_params", "sslrootcert=" + VALUE)));
    assertTrue(source.hasNoDataSource());
  }

  @Test
  void connectionPropertiesInTheSourceConfigAreIgnored() throws Exception {
    final TestSource source = new TestSource();
    source.createDatabase(config().put("jdbc_url_params", "socket_timeout=1").put("connection_properties", "sslrootcert=" + VALUE));
    assertEquals(Map.of("socket_timeout", "1"), source.dataSourceProperties());
  }

  private static class TestSource extends ClickHouseSource {

    TestSource() {
      // A non-null quote string keeps createDatabase from opening a connection.
      quoteString = "`";
    }

    boolean hasNoDataSource() {
      return dataSources.isEmpty();
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    Map<String, String> dataSourceProperties() {
      final Properties properties = ((HikariDataSource) dataSources.iterator().next()).getDataSourceProperties();
      return Map.copyOf((Map) properties);
    }

  }

}
