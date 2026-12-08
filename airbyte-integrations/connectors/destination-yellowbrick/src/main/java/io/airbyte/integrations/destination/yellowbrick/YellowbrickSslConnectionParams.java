/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */

package io.airbyte.integrations.destination.yellowbrick;

import com.fasterxml.jackson.databind.JsonNode;
import io.airbyte.commons.exceptions.ConfigErrorException;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.SecureRandom;
import java.security.cert.Certificate;
import java.security.cert.CertificateException;
import java.security.cert.CertificateFactory;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * Builds the JDBC SSL parameters for the ssl_mode object of the connector configuration.
 */
public final class YellowbrickSslConnectionParams {

  public static final String PARAM_SSL = "ssl";
  public static final String PARAM_SSL_MODE = "ssl_mode";
  public static final String PARAM_MODE = "mode";
  public static final String DISABLE = "disable";

  static final String INVALID_CA_CERTIFICATE_MESSAGE = "The CA certificate is not a valid PEM certificate.";
  static final String TRUST_STORE_FAILURE_MESSAGE = "Could not build the SSL trust store from the provided certificates.";

  static final String TRUST_STORE_PROPERTY = "javax.net.ssl.trustStore";
  static final String TRUST_STORE_PASSWORD_PROPERTY = "javax.net.ssl.trustStorePassword";
  static final String TRUST_STORE_TYPE_PROPERTY = "javax.net.ssl.trustStoreType";

  private static final String VERIFY_CA = "verify-ca";
  private static final String VERIFY_FULL = "verify-full";
  private static final String PARAM_SSLMODE = "sslmode";
  private static final String PARAM_SSLFACTORY = "sslfactory";
  private static final String PARAM_CA_CERTIFICATE = "ca_certificate";
  private static final String PARAM_CLIENT_CERTIFICATE = "client_certificate";
  private static final String PARAM_CLIENT_KEY_PASSWORD = "client_key_password";

  // This factory uses the default SSL context of the JVM, which reads the trust store that the
  // javax.net.ssl.trustStore system properties name.
  private static final String DEFAULT_JAVA_SSL_FACTORY = "org.postgresql.ssl.DefaultJavaSSLFactory";

  // A JKS store accepts every character in its password. A PKCS12 store accepts printable ASCII
  // only.
  private static final String TRUST_STORE_TYPE = "JKS";
  private static final String CA_ALIAS_PREFIX = "ca-certificate-";
  private static final String CLIENT_ALIAS_PREFIX = "client-certificate-";
  private static final int GENERATED_PASSWORD_LENGTH = 32;
  private static final String PASSWORD_ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789";

  private YellowbrickSslConnectionParams() {}

  public static Map<String, String> build(final JsonNode sslMode) {
    if (sslMode == null || sslMode.isNull()) {
      return Map.of();
    }
    final String mode = sslMode.get(PARAM_MODE).asText();
    switch (mode) {
      case VERIFY_CA:
        installTrustStore(parseCaCertificates(text(sslMode, PARAM_CA_CERTIFICATE)), List.of(), text(sslMode, PARAM_CLIENT_KEY_PASSWORD));
        return verifiedConnectionParams(mode);
      case VERIFY_FULL:
        // Only the first certificate of the client certificate field becomes a trust anchor. The
        // issuers of a client certificate chain must not extend the set of trusted CAs.
        installTrustStore(
            parseCaCertificates(text(sslMode, PARAM_CA_CERTIFICATE)),
            parseCertificatesOrEmpty(text(sslMode, PARAM_CLIENT_CERTIFICATE)).stream().limit(1).collect(Collectors.toList()),
            text(sslMode, PARAM_CLIENT_KEY_PASSWORD));
        return verifiedConnectionParams(mode);
      default:
        return Map.of(PARAM_SSL, "true", PARAM_SSLMODE, mode);
    }
  }

  private static Map<String, String> verifiedConnectionParams(final String mode) {
    return Map.of(PARAM_SSL, "true", PARAM_SSLMODE, mode, PARAM_SSLFACTORY, DEFAULT_JAVA_SSL_FACTORY);
  }

  private static String text(final JsonNode sslMode, final String field) {
    return sslMode.hasNonNull(field) ? sslMode.get(field).asText() : "";
  }

  /**
   * Writes the certificates to a trust store and makes it the trust store of the JVM.
   *
   * The store is built in this process and saved in a directory that only the connector user can
   * read. The password protects the store file. When the configuration has no password, a random one
   * is used.
   */
  private static void installTrustStore(final List<Certificate> caCertificates,
                                        final List<Certificate> clientCertificates,
                                        final String password) {
    final String storePassword = password.isEmpty() ? generatePassword() : password;
    try {
      final KeyStore trustStore = KeyStore.getInstance(TRUST_STORE_TYPE);
      trustStore.load(null, null);
      for (int i = 0; i < caCertificates.size(); i++) {
        trustStore.setCertificateEntry(CA_ALIAS_PREFIX + i, caCertificates.get(i));
      }
      for (int i = 0; i < clientCertificates.size(); i++) {
        trustStore.setCertificateEntry(CLIENT_ALIAS_PREFIX + i, clientCertificates.get(i));
      }
      final Path trustStorePath = createTrustStorePath();
      try (final OutputStream output = Files.newOutputStream(trustStorePath)) {
        trustStore.store(output, storePassword.toCharArray());
      }
      System.setProperty(TRUST_STORE_PROPERTY, trustStorePath.toString());
      System.setProperty(TRUST_STORE_PASSWORD_PROPERTY, storePassword);
      System.setProperty(TRUST_STORE_TYPE_PROPERTY, TRUST_STORE_TYPE);
    } catch (final GeneralSecurityException e) {
      throw new ConfigErrorException(TRUST_STORE_FAILURE_MESSAGE, e);
    } catch (final IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  private static Path createTrustStorePath() throws IOException {
    // createTempDirectory gives access to the owner only.
    final Path directory = Files.createTempDirectory("destination-yellowbrick-ssl");
    final Path trustStorePath = directory.resolve("truststore.jks");
    // Files registered later are deleted first, so the directory is empty when it is deleted.
    directory.toFile().deleteOnExit();
    trustStorePath.toFile().deleteOnExit();
    return trustStorePath;
  }

  private static List<Certificate> parseCaCertificates(final String pem) {
    final List<Certificate> certificates = parseCertificatesOrEmpty(pem);
    if (certificates.isEmpty()) {
      throw new ConfigErrorException(INVALID_CA_CERTIFICATE_MESSAGE);
    }
    return certificates;
  }

  // The parser exception is dropped so that no part of a certificate reaches the logs.
  private static List<Certificate> parseCertificatesOrEmpty(final String pem) {
    try {
      return new ArrayList<>(CertificateFactory.getInstance("X.509")
          .generateCertificates(new ByteArrayInputStream(pem.getBytes(StandardCharsets.UTF_8))));
    } catch (final CertificateException e) {
      return List.of();
    }
  }

  private static String generatePassword() {
    final SecureRandom random = new SecureRandom();
    final StringBuilder password = new StringBuilder(GENERATED_PASSWORD_LENGTH);
    for (int i = 0; i < GENERATED_PASSWORD_LENGTH; i++) {
      password.append(PASSWORD_ALPHABET.charAt(random.nextInt(PASSWORD_ALPHABET.length())));
    }
    return password.toString();
  }

}
