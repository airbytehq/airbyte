/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */

package io.airbyte.integrations.source.oracle;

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

class OracleSourceConnectionSettingsTest {

  private static final String VALUE = "valueThatMustNotBeEchoed";

  private static ObjectNode config() {
    return (ObjectNode) Jsons.deserialize("""
                                          {
                                            "host": "localhost",
                                            "port": 1521,
                                            "username": "ora",
                                            "password": "pwd",
                                            "connection_data": {"connection_type": "sid", "sid": "ora_db"}
                                          }
                                          """);
  }

  private static ObjectNode serviceNameConfig(final String serviceName) {
    final ObjectNode config = config();
    config.set("connection_data", Jsons.jsonNode(Map.of("connection_type", "service_name", "service_name", serviceName)));
    return config;
  }

  private static ObjectNode legacySidConfig(final String sid) {
    final ObjectNode config = config();
    config.remove("connection_data");
    return config.put("sid", sid);
  }

  private static String jdbcUrl(final JsonNode config) {
    return new OracleSource().toDatabaseConfig(config).get(JdbcUtils.JDBC_URL_KEY).asText();
  }

  private static void assertConfigError(final String expectedMessage, final JsonNode config) {
    final ConfigErrorException error = assertThrows(ConfigErrorException.class, () -> new OracleSource().toDatabaseConfig(config));
    assertEquals(expectedMessage, error.getMessage());
  }

  @ParameterizedTest
  @ValueSource(strings = {"localhost", "db.example.com", "DB-1.example.com", "my_host", "db.example.com.", "10.0.0.5", "2001:db8::1", "[2001:db8::1]",
    "::1", "::ffff:10.0.0.5"})
  void acceptsHostNamesAndAddresses(final String host) {
    assertEquals(
        "jdbc:oracle:thin:@(DESCRIPTION=(ADDRESS=(PROTOCOL=TCP)(HOST=" + host + ")(PORT=1521))(CONNECT_DATA=(SID=ora_db)))",
        jdbcUrl(config().put("host", host)));
  }

  @ParameterizedTest
  @ValueSource(strings = {"", " ", "a)(HOST=b", "a(b", "a=b", "a b", "a\tb", "a/b", "a,b", "a@b", "-a", "a..", ".", "a:b", "[::1", "2001:db8::zz",
    "::1%0)(HOST=other", "[::1%0)(HOST=other]", "fe80::1%eth0"})
  void rejectsHostsThatAreNotOneNameOrAddress(final String host) {
    assertConfigError(OracleConnectionValidation.HOST_MESSAGE, config().put("host", host));
  }

  @ParameterizedTest
  @ValueSource(strings = {"ORCL", "ora_db", "db.example.com", "PDB$SEED", "A#1", "my-db"})
  void acceptsSidAndServiceNames(final String name) {
    final ObjectNode sidConfig = config();
    ((ObjectNode) sidConfig.get("connection_data")).put("sid", name);
    assertTrue(jdbcUrl(sidConfig).endsWith("(CONNECT_DATA=(SID=" + name + ")))"));
    assertTrue(jdbcUrl(legacySidConfig(name)).endsWith("(CONNECT_DATA=(SID=" + name + ")))"));
    assertTrue(jdbcUrl(serviceNameConfig(name)).endsWith("(CONNECT_DATA=(SERVICE_NAME=" + name + ")))"));
  }

  @ParameterizedTest
  @ValueSource(strings = {"", " ", "x)(SERVER=y", "a(b", "a=b", "a b", "a\nb", "a/b", "a,b"})
  void rejectsSidAndServiceNamesWithOtherCharacters(final String name) {
    final ObjectNode sidConfig = config();
    ((ObjectNode) sidConfig.get("connection_data")).put("sid", name);
    assertConfigError(OracleConnectionValidation.SID_MESSAGE, sidConfig);
    assertConfigError(OracleConnectionValidation.SID_MESSAGE, legacySidConfig(name));
    assertConfigError(OracleConnectionValidation.SERVICE_NAME_MESSAGE, serviceNameConfig(name));
  }

  @ParameterizedTest
  @ValueSource(strings = {
    "defaultRowPrefetch=20&oracle.net.CONNECT_TIMEOUT=10000&oracle.net.READ_TIMEOUT=30000",
    "DEFAULTROWPREFETCH=20",
    "defaultRowPrefetch=20&",
    "useFetchSizeWithLongColumn=true&oracle.jdbc.ReadTimeout=60000&oracle.jdbc.defaultLobPrefetchSize=4000",
    "oracle.net.ssl_server_dn_match=true&ssl_server_dn_match=true&oracle.net.keepAlive=true",
    "defaultBatchValue=10&RETRY_COUNT=3&RETRY_DELAY=5",
    "oracle.net.encryption_types_client=( AES256 )"
  })
  void acceptsListedJdbcUrlParams(final String jdbcUrlParams) {
    assertDoesNotThrow(() -> new OracleSource().toDatabaseConfig(config().put("jdbc_url_params", jdbcUrlParams)));
  }

  @Test
  void acceptsEveryListedName() {
    for (final String name : OracleConnectionValidation.ALLOWED_JDBC_URL_PARAMS) {
      assertDoesNotThrow(() -> OracleConnectionValidation.jdbcUrlParams(name + "=1"), name);
    }
  }

  @Test
  void acceptsAConfigWithoutJdbcUrlParams() {
    assertDoesNotThrow(() -> new OracleSource().toDatabaseConfig(config()));
    assertDoesNotThrow(() -> new OracleSource().toDatabaseConfig(config().put("jdbc_url_params", "")));
  }

  @ParameterizedTest
  @ValueSource(strings = {
    "oracle.net.tns_admin",
    "oracle.net.wallet_location",
    "oracle.net.wallet_password",
    "oracle.net.profile",
    "oracle.net.authentication_services",
    "oracle.net.kerberos5_cc_name",
    "oracle.net.ldap.ssl.keyStore",
    "oracle.net.ldap.ssl.trustStore",
    "oracle.net.ldap.ssl.walletLocation",
    "oracle.jdbc.config.file",
    "oracle.jdbc.sqlErrorTranslationFile",
    "oracle.jdbc.proxyClientName",
    "javax.net.ssl.keyStore",
    "javax.net.ssl.keyStorePassword",
    "javax.net.ssl.trustStore",
    "javax.net.ssl.trustStorePassword",
    "internal_logon",
    "protocol",
    "user",
    "password",
    "database",
    "server",
    "anyOtherName",
    " defaultRowPrefetch"
  })
  void rejectsNamesOutsideTheList(final String name) {
    assertConfigError(OracleConnectionValidation.JDBC_URL_PARAMS_NAME_MESSAGE, config().put("jdbc_url_params", name + "=" + VALUE));
    assertConfigError(OracleConnectionValidation.JDBC_URL_PARAMS_NAME_MESSAGE,
        config().put("jdbc_url_params", "defaultRowPrefetch=20&" + name + "=" + VALUE));
  }

  @ParameterizedTest
  @ValueSource(strings = {
    "defaultRowPrefetch",
    "defaultRowPrefetch=",
    "=" + VALUE,
    "defaultRowPrefetch=20=",
    "defaultRowPrefetch=20=" + VALUE,
    "defaultRowPrefetch=20&&oracle.net.keepAlive=true",
    "&defaultRowPrefetch=20",
    "defaultRowPrefetch=20;oracle.net.tns_admin=" + VALUE
  })
  void rejectsPairsThatAreNotNameAndValue(final String jdbcUrlParams) {
    assertConfigError(OracleConnectionValidation.JDBC_URL_PARAMS_FORMAT_MESSAGE, config().put("jdbc_url_params", jdbcUrlParams));
  }

  @Test
  void listedJdbcUrlParamsReachTheDataSource() throws Exception {
    final TestOracleSource source = new TestOracleSource();
    source.createDatabase(config().put("jdbc_url_params", "defaultRowPrefetch=20&oracle.net.CONNECT_TIMEOUT=10000"));
    assertEquals(Map.of("defaultRowPrefetch", "20", "oracle.net.CONNECT_TIMEOUT", "10000"), source.dataSourceProperties());
  }

  @Test
  void aNameOutsideTheListStopsBeforeTheDataSourceIsBuilt() {
    final TestOracleSource source = new TestOracleSource();
    assertThrows(ConfigErrorException.class,
        () -> source.createDatabase(config().put("jdbc_url_params", "oracle.net.wallet_location=" + VALUE)));
    assertTrue(source.hasNoDataSource());
  }

  @Test
  void connectionPropertiesInTheSourceConfigAreIgnored() throws Exception {
    final TestOracleSource source = new TestOracleSource();
    source.createDatabase(config()
        .put("jdbc_url_params", "defaultRowPrefetch=20")
        .put("connection_properties", "oracle.net.wallet_location=" + VALUE));
    assertEquals(Map.of("defaultRowPrefetch", "20"), source.dataSourceProperties());
  }

  private static class TestOracleSource extends OracleSource {

    TestOracleSource() {
      // A non-null quote string keeps createDatabase from opening a connection.
      quoteString = "\"";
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
