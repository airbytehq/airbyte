/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */

package io.airbyte.integrations.source.singlestore;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.google.common.collect.ImmutableMap;
import com.singlestore.jdbc.Configuration;
import io.airbyte.cdk.db.jdbc.JdbcUtils;
import io.airbyte.commons.exceptions.ConfigErrorException;
import io.airbyte.commons.json.Jsons;
import io.airbyte.protocol.models.v0.AirbyteConnectionStatus.Status;
import io.airbyte.protocol.models.v0.ConfiguredAirbyteCatalog;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

public class SingleStoreSourceTest {

  private static final String EXPECTED_JDBC_ESCAPED_URL = "jdbc:singlestore://localhost:1111/db%2Ffoo?";

  public SingleStoreSource source() {
    return new SingleStoreSource();
  }

  @Test
  void testJdbcUrlWithEscapedDatabaseName() {
    final JsonNode jdbcConfig = source().toDatabaseConfig(buildConfigEscapingNeeded());
    assertNotNull(jdbcConfig.get(JdbcUtils.JDBC_URL_KEY).asText());
    assertTrue(
        jdbcConfig.get(JdbcUtils.JDBC_URL_KEY).asText().startsWith(EXPECTED_JDBC_ESCAPED_URL));
  }

  @Test
  void testJdbcUrlWithSslParameters() {
    final JsonNode jdbcConfig = source().toDatabaseConfig(Jsons.jsonNode(
        ImmutableMap.of(JdbcUtils.HOST_KEY, "localhost", JdbcUtils.PORT_KEY, 3306,
            JdbcUtils.USERNAME_KEY, "user", JdbcUtils.DATABASE_KEY, "db", JdbcUtils.SSL_MODE_KEY,
            Jsons.jsonNode(ImmutableMap.of("mode", "verify-full", "client_key", "test_client_key",
                "client_key_password", "password")))));
    String jdbcUrl = jdbcConfig.get(JdbcUtils.JDBC_URL_KEY).asText();
    assertEquals(
        "jdbc:singlestore://localhost:3306/db?yearIsDateType=false&tinyInt1isBit=false&_connector_name=Airbyte Source Connector&sslMode=VERIFY_FULL",
        jdbcUrl);
  }

  @ParameterizedTest
  @ValueSource(strings = {"jdbc_url_params", "connection_properties"})
  void testRejectsRestrictedParametersOnCheckAndRead(String field) throws Exception {
    ObjectNode config = (ObjectNode) buildConfigEscapingNeeded();
    config.put(field, "connectTimeout=1000&clientCertificateKeyStoreUrl=value-must-not-appear");
    assertThrows(ConfigErrorException.class, () -> source().toDatabaseConfig(config));
    var status = source().check(config);
    assertEquals(Status.FAILED, status.getStatus());
    assertFalse(status.getMessage().contains("value-must-not-appear"));
    assertThrows(ConfigErrorException.class,
        () -> source().read(config, new ConfiguredAirbyteCatalog().withStreams(List.of()), null));
  }

  @Test
  void testNormalParametersReachTheDriver() throws Exception {
    ObjectNode config = (ObjectNode) buildConfigEscapingNeeded();
    config.put(JdbcUtils.JDBC_URL_PARAMS_KEY, "connectTimeout=1234&unknownDriverProperty=value");
    String jdbcUrl = source().toDatabaseConfig(config).get(JdbcUtils.JDBC_URL_KEY).asText();
    var parsed = Configuration.parse(jdbcUrl);
    assertEquals(1234, parsed.connectTimeout());
    assertEquals("value", parsed.nonMappedOptions().getProperty("unknownDriverProperty"));
  }

  @ParameterizedTest
  @ValueSource(strings = {"::1", "[::1]", "2001:db8::1"})
  void testIpv6ReachesTheDriverWithTheConfiguredPort(String host) throws Exception {
    ObjectNode config = (ObjectNode) buildConfigEscapingNeeded();
    config.put(JdbcUtils.HOST_KEY, host);
    String jdbcUrl = source().toDatabaseConfig(config).get(JdbcUtils.JDBC_URL_KEY).asText();
    var address = Configuration.parse(jdbcUrl).addresses().getFirst();
    assertEquals(host.replace("[", "").replace("]", ""), address.host);
    assertEquals(1111, address.port);
  }

  @Test
  void testHostCannotAddJdbcParameters() {
    ObjectNode config = (ObjectNode) buildConfigEscapingNeeded();
    config.put(JdbcUtils.HOST_KEY, "localhost/database?keyStore=value-must-not-appear");
    ConfigErrorException error = assertThrows(ConfigErrorException.class, () -> source().toDatabaseConfig(config));
    assertEquals(SingleStoreHost.HOST_SYNTAX_MESSAGE, error.getMessage());
  }

  @Test
  void testPortCannotAddJdbcParameters() {
    ObjectNode config = (ObjectNode) buildConfigEscapingNeeded();
    config.put(JdbcUtils.PORT_KEY, "3306/database?keyStore=value-must-not-appear");
    ConfigErrorException error = assertThrows(ConfigErrorException.class, () -> source().toDatabaseConfig(config));
    assertEquals("Enter a valid number in Port.", error.getMessage());
  }

  @Test
  void testConnectorGeneratedKeyStoreParametersAreKept() {
    String parameters = source().toJDBCQueryParams(ImmutableMap.of(
        "clientCertificateKeyStoreUrl", "file:/generated-client.p12", "trustCertificateKeyStoreUrl", "file:/generated-ca.p12"));
    assertTrue(parameters.contains("keyStore=file:/generated-client.p12"));
    assertTrue(parameters.contains("trustStore=file:/generated-ca.p12"));
  }

  private JsonNode buildConfigEscapingNeeded() {
    return Jsons.jsonNode(ImmutableMap.of(JdbcUtils.HOST_KEY, "localhost", JdbcUtils.PORT_KEY, 1111,
        JdbcUtils.USERNAME_KEY, "user", JdbcUtils.DATABASE_KEY, "db/foo"));
  }

}
