/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */

package io.airbyte.integrations.destination.yellowbrick;

import static io.airbyte.integrations.destination.yellowbrick.YellowbrickSslConnectionParams.TRUST_STORE_PASSWORD_PROPERTY;
import static io.airbyte.integrations.destination.yellowbrick.YellowbrickSslConnectionParams.TRUST_STORE_PROPERTY;
import static io.airbyte.integrations.destination.yellowbrick.YellowbrickSslConnectionParams.TRUST_STORE_TYPE_PROPERTY;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.NullNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.airbyte.commons.exceptions.ConfigErrorException;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.security.KeyStore;
import java.security.cert.Certificate;
import java.security.cert.CertificateFactory;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

class YellowbrickSslConnectionParamsTest {

  private static final ObjectMapper MAPPER = new ObjectMapper();
  private static final List<String> TRUST_STORE_PROPERTIES =
      List.of(TRUST_STORE_PROPERTY, TRUST_STORE_PASSWORD_PROPERTY, TRUST_STORE_TYPE_PROPERTY);
  // The connector does not read the client key, so the tests need no real key.
  private static final String CLIENT_KEY_PLACEHOLDER = "client-key-placeholder";

  private static final String CA_PEM = resource("ssl/ca.crt");
  private static final String OTHER_CA_PEM = resource("ssl/other-ca.crt");
  private static final String CLIENT_PEM = resource("ssl/client.crt");
  private static final Certificate CA = certificate(CA_PEM);
  private static final Certificate OTHER_CA = certificate(OTHER_CA_PEM);
  private static final Certificate CLIENT = certificate(CLIENT_PEM);

  private final Map<String, String> savedProperties = new HashMap<>();
  private Set<String> workingDirectoryBefore;

  @BeforeEach
  void saveState() throws IOException {
    for (final String name : TRUST_STORE_PROPERTIES) {
      savedProperties.put(name, System.getProperty(name));
      System.clearProperty(name);
    }
    workingDirectoryBefore = workingDirectoryEntries();
  }

  @AfterEach
  void restoreState() {
    savedProperties.forEach((name, value) -> {
      if (value == null) {
        System.clearProperty(name);
      } else {
        System.setProperty(name, value);
      }
    });
  }

  static Stream<String> passwords() {
    return Stream.of(
        "plain",
        "two words",
        "three  words here",
        " leading and trailing space ",
        "-leading-dash",
        "abc -keystore other -storetype JKS",
        "\"double\" and 'single' quotes",
        "back\\slash $VAR `tick` ;|&",
        "tab\tand\nnew line",
        "pässwörd ключ");
  }

  @ParameterizedTest
  @MethodSource("passwords")
  void verifyCaStoresTheCaCertificateUnderTheWholePassword(final String password) throws Exception {
    final Map<String, String> params = YellowbrickSslConnectionParams.build(verifyCa(CA_PEM).put("client_key_password", password));

    assertEquals(verifiedParams("verify-ca"), params);
    assertEquals(password, System.getProperty(TRUST_STORE_PASSWORD_PROPERTY));
    assertEquals(Set.of(CA), installedTrustStoreCertificates());
    assertEquals(workingDirectoryBefore, workingDirectoryEntries());
  }

  @ParameterizedTest
  @MethodSource("passwords")
  void verifyFullStoresTheCaAndClientCertificatesUnderTheWholePassword(final String password) throws Exception {
    final Map<String, String> params =
        YellowbrickSslConnectionParams.build(verifyFull(CA_PEM, CLIENT_PEM).put("client_key_password", password));

    assertEquals(verifiedParams("verify-full"), params);
    assertEquals(password, System.getProperty(TRUST_STORE_PASSWORD_PROPERTY));
    assertEquals(Set.of(CA, CLIENT), installedTrustStoreCertificates());
    assertEquals(workingDirectoryBefore, workingDirectoryEntries());
  }

  @Test
  void theTrustStoreIsTheOnlyFileInADirectoryPrivateToTheOwner() throws Exception {
    YellowbrickSslConnectionParams.build(verifyFull(CA_PEM, CLIENT_PEM));

    final Path trustStorePath = Path.of(System.getProperty(TRUST_STORE_PROPERTY));
    final Path directory = trustStorePath.getParent();
    try (final Stream<Path> entries = Files.list(directory)) {
      assertEquals(List.of(trustStorePath), entries.collect(Collectors.toList()));
    }
    assertEquals(
        Set.of(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE, PosixFilePermission.OWNER_EXECUTE),
        Files.getPosixFilePermissions(directory));
    assertNotEquals(Path.of("").toAbsolutePath(), directory);
  }

  @ParameterizedTest
  @NullAndEmptySource
  void anAbsentPasswordIsReplacedByAGeneratedOne(final String password) throws Exception {
    final ObjectNode sslMode = verifyCa(CA_PEM);
    if (password != null) {
      sslMode.put("client_key_password", password);
    }

    YellowbrickSslConnectionParams.build(sslMode);

    assertFalse(System.getProperty(TRUST_STORE_PASSWORD_PROPERTY).isEmpty());
    assertEquals(Set.of(CA), installedTrustStoreCertificates());
  }

  @Test
  void everyCertificateOfACaBundleIsTrusted() throws Exception {
    YellowbrickSslConnectionParams.build(verifyCa(CA_PEM + OTHER_CA_PEM));

    assertEquals(Set.of(CA, OTHER_CA), installedTrustStoreCertificates());
  }

  @Test
  void verifyFullDoesNotTrustTheIssuersInAClientCertificateChain() throws Exception {
    YellowbrickSslConnectionParams.build(verifyFull(CA_PEM, CLIENT_PEM + OTHER_CA_PEM));

    assertEquals(Set.of(CA, CLIENT), installedTrustStoreCertificates());
  }

  @Test
  void verifyFullIgnoresAClientCertificateThatIsNotACertificate() throws Exception {
    final Map<String, String> params = YellowbrickSslConnectionParams.build(verifyFull(CA_PEM, "not-a-certificate"));

    assertEquals(verifiedParams("verify-full"), params);
    assertEquals(Set.of(CA), installedTrustStoreCertificates());
  }

  @ParameterizedTest
  @ValueSource(strings = {
    "",
    "not-a-certificate",
    "-----BEGIN CERTIFICATE-----\nbm90LWEtY2VydGlmaWNhdGU=\n-----END CERTIFICATE-----\n"
  })
  void anInvalidCaCertificateIsAConfigErrorThatDoesNotEchoTheValue(final String caCertificate) {
    for (final JsonNode sslMode : List.of(verifyCa(caCertificate), verifyFull(caCertificate, CLIENT_PEM))) {
      final ConfigErrorException error = assertThrows(ConfigErrorException.class, () -> YellowbrickSslConnectionParams.build(sslMode));
      assertEquals(YellowbrickSslConnectionParams.INVALID_CA_CERTIFICATE_MESSAGE, error.getMessage());
      assertNull(error.getCause());
    }
    assertNull(System.getProperty(TRUST_STORE_PROPERTY));
  }

  @Test
  void aMissingCaCertificateIsAConfigError() {
    final ObjectNode sslMode = MAPPER.createObjectNode().put("mode", "verify-ca");

    final ConfigErrorException error = assertThrows(ConfigErrorException.class, () -> YellowbrickSslConnectionParams.build(sslMode));

    assertEquals(YellowbrickSslConnectionParams.INVALID_CA_CERTIFICATE_MESSAGE, error.getMessage());
  }

  @ParameterizedTest
  @ValueSource(strings = {"allow", "prefer", "require"})
  void modesWithoutCertificatesOnlySetTheSslMode(final String mode) {
    final Map<String, String> params = YellowbrickSslConnectionParams.build(MAPPER.createObjectNode().put("mode", mode));

    assertEquals(Map.of("ssl", "true", "sslmode", mode), params);
    assertNull(System.getProperty(TRUST_STORE_PROPERTY));
  }

  @Test
  void aNullSslModeGivesNoParameters() {
    assertTrue(YellowbrickSslConnectionParams.build(NullNode.getInstance()).isEmpty());
    assertTrue(YellowbrickSslConnectionParams.build(null).isEmpty());
  }

  @Test
  void theDestinationUsesTheBuiltParameters() throws Exception {
    final ObjectNode config = MAPPER.createObjectNode();
    config.put("ssl", true);
    config.set("ssl_mode", verifyCa(CA_PEM).put("client_key_password", "two words"));

    final Map<String, String> params = new ExposedDestination().defaultConnectionProperties(config);

    assertEquals(verifiedParams("verify-ca"), params);
    assertEquals("two words", System.getProperty(TRUST_STORE_PASSWORD_PROPERTY));
    assertEquals(Set.of(CA), installedTrustStoreCertificates());
  }

  @Test
  void theDestinationKeepsTheDisableAndDefaultModes() {
    final ObjectNode disabled = MAPPER.createObjectNode();
    disabled.set("ssl_mode", MAPPER.createObjectNode().put("mode", "disable"));

    assertEquals(Map.of("sslmode", "disable"), new ExposedDestination().defaultConnectionProperties(disabled));
    assertEquals(
        Map.of("ssl", "true", "sslmode", "require"),
        new ExposedDestination().defaultConnectionProperties(MAPPER.createObjectNode()));
    assertTrue(new ExposedDestination().defaultConnectionProperties(MAPPER.createObjectNode().put("ssl", false)).isEmpty());
  }

  private static final class ExposedDestination extends YellowbrickDestination {

    Map<String, String> defaultConnectionProperties(final JsonNode config) {
      return getDefaultConnectionProperties(config);
    }

  }

  private static ObjectNode verifyCa(final String caCertificate) {
    return MAPPER.createObjectNode().put("mode", "verify-ca").put("ca_certificate", caCertificate);
  }

  private static ObjectNode verifyFull(final String caCertificate, final String clientCertificate) {
    return MAPPER.createObjectNode()
        .put("mode", "verify-full")
        .put("ca_certificate", caCertificate)
        .put("client_certificate", clientCertificate)
        .put("client_key", CLIENT_KEY_PLACEHOLDER);
  }

  private static Map<String, String> verifiedParams(final String mode) {
    return Map.of("ssl", "true", "sslmode", mode, "sslfactory", "org.postgresql.ssl.DefaultJavaSSLFactory");
  }

  /**
   * Loads the trust store the same way the JVM does: from the three system properties.
   */
  private static Set<Certificate> installedTrustStoreCertificates() throws Exception {
    final KeyStore trustStore = KeyStore.getInstance(System.getProperty(TRUST_STORE_TYPE_PROPERTY));
    try (final InputStream input = Files.newInputStream(Path.of(System.getProperty(TRUST_STORE_PROPERTY)))) {
      trustStore.load(input, System.getProperty(TRUST_STORE_PASSWORD_PROPERTY).toCharArray());
    }
    final Set<Certificate> certificates = new HashSet<>();
    for (final String alias : Collections.list(trustStore.aliases())) {
      certificates.add(trustStore.getCertificate(alias));
    }
    return certificates;
  }

  private static Set<String> workingDirectoryEntries() throws IOException {
    try (final Stream<Path> entries = Files.list(Path.of("").toAbsolutePath())) {
      return entries.map(path -> path.getFileName().toString()).collect(Collectors.toSet());
    }
  }

  private static String resource(final String name) {
    try (final InputStream input = YellowbrickSslConnectionParamsTest.class.getClassLoader().getResourceAsStream(name)) {
      return new String(input.readAllBytes(), StandardCharsets.UTF_8);
    } catch (final IOException e) {
      throw new IllegalStateException(e);
    }
  }

  private static Certificate certificate(final String pem) {
    try {
      return CertificateFactory.getInstance("X.509").generateCertificate(new ByteArrayInputStream(pem.getBytes(StandardCharsets.UTF_8)));
    } catch (final Exception e) {
      throw new IllegalStateException(e);
    }
  }

}
