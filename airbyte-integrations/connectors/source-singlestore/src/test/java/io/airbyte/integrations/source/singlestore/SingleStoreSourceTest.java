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

  private static final String CA_CERTIFICATE = """
                                               -----BEGIN CERTIFICATE-----\\n" +
                                               "MIIDAzCCAeugAwIBAgIBATANBgkqhkiG9w0BAQsFADA8MTowOAYDVQQDDDFNeVNR\\n" +
                                               "TF9TZXJ2ZXJfOC4wLjMwX0F1dG9fR2VuZXJhdGVkX0NBX0NlcnRpZmljYXRlMB4X\\n" +
                                               "DTIyMDgwODA1NDMwOFoXDTMyMDgwNTA1NDMwOFowPDE6MDgGA1UEAwwxTXlTUUxf\\n" +
                                               "U2VydmVyXzguMC4zMF9BdXRvX0dlbmVyYXRlZF9DQV9DZXJ0aWZpY2F0ZTCCASIw\\n" +
                                               "DQYJKoZIhvcNAQEBBQADggEPADCCAQoCggEBAKb2tDaE4TO/4xKRZ0QqpB4ho3cy\\n" +
                                               "daw85Sn8VNLa42EJgZVpSr0WCFl11Go7r0O2TMvceaWsnJU7FLhYHSR+Dlm62yVO\\n" +
                                               "0DsnMOC0kUoDnjSE/PmponWnoC79fgXV7AwKxSW4LLxYlPHQb4Kb7rv+UJ3KbxZz\\n" +
                                               "zB7JEm9WQCJ/byn1/jxQtoPGvWL2csX3RFr9QNh8UgpOBQsbebeLWNgxdYda2sz3\\n" +
                                               "kJcwk754Vj1mx6iszjLP0oHZu+RuoM+xIrpDmpPNMW/0rQl6q+vCymNxaxX8+MuW\\n" +
                                               "czRJ1hjh4cVjArp8YhJCEMVaLajVkhbzYaPRsdW1NGjh+C3eZnOm5fRi35kCAwEA\\n" +
                                               "AaMQMA4wDAYDVR0TBAUwAwEB/zANBgkqhkiG9w0BAQsFAAOCAQEAWKlbtUosXVy7\\n" +
                                               "LbFEuL3c2Igs023v0mQNvtZVBl5Qpsxpc3+ybmQfksEQoPxPKmWpsnWv5Bsvt335\\n" +
                                               "/NHv1wSajHEpoyDBtF1QT2rR/kjezFpiH9AY3xwtBdZhTDlc5UBrpyv+Issn1CZF\\n" +
                                               "edcIk54Gzxifn+Et5WP8b6HV/ehdE0qQPtHDmendEaIHXg12/NE+hj3DocSVm8w/\\n" +
                                               "LUNeYd9wXefwMrEWwDn0DZSsShZmgJoppA15qOnq+FVW/bhZwRv5L4l3AJv0SGoA\\n" +
                                               "o7DXxD0VGHDA6aC4tJssZbrnoDCBPzYmt9s9GwVupuEroJHZ0Wks4pt4Wx50DUgA\\n" +
                                               "KC3v0Mo/gg==\\n" +
                                               "-----END CERTIFICATE-----
                                               """;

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

  @ParameterizedTest
  @ValueSource(strings = {"allowLocalInfile=true", "socketFactory=unused"})
  void testSslPasswordCannotAddJdbcParameters(String option) throws Exception {
    ObjectNode config = (ObjectNode) buildConfigEscapingNeeded();
    config.set(JdbcUtils.SSL_MODE_KEY, Jsons.jsonNode(ImmutableMap.of("mode", "verify-ca", "ca_certificate", CA_CERTIFICATE,
        "client_key_password", "value-must-not-appear&" + option)));
    ConfigErrorException error = assertThrows(ConfigErrorException.class, () -> source().toDatabaseConfig(config));
    assertEquals("The client_key_password field must not contain '&'.", error.getMessage());
    assertNull(error.getCause());
    var status = source().check(config);
    assertEquals(Status.FAILED, status.getStatus());
    assertFalse(status.getMessage().contains("value-must-not-appear"));
    assertThrows(ConfigErrorException.class,
        () -> source().read(config, new ConfiguredAirbyteCatalog().withStreams(List.of()), null));
  }

  @Test
  void testSslPasswordPreservesOtherCharacters() throws Exception {
    String parameters = source().toJDBCQueryParams(ImmutableMap.of("clientCertificateKeyStorePassword", "test pass=word"));
    var parsed = Configuration.parse("jdbc:singlestore://localhost:3306/db?" + parameters);
    assertEquals("test pass=word", parsed.keyStorePassword());
  }

  private JsonNode buildConfigEscapingNeeded() {
    return Jsons.jsonNode(ImmutableMap.of(JdbcUtils.HOST_KEY, "localhost", JdbcUtils.PORT_KEY, 1111,
        JdbcUtils.USERNAME_KEY, "user", JdbcUtils.DATABASE_KEY, "db/foo"));
  }

}
