/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */

package io.airbyte.integrations.destination.redis;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.google.common.collect.ImmutableMap;
import io.airbyte.commons.json.Jsons;
import io.airbyte.protocol.models.v0.AirbyteConnectionStatus;
import java.io.StringWriter;
import java.math.BigInteger;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.SecureRandom;
import java.security.cert.X509Certificate;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Date;
import javax.security.auth.x500.X500Principal;
import org.bouncycastle.asn1.x509.BasicConstraints;
import org.bouncycastle.asn1.x509.Extension;
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter;
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder;
import org.bouncycastle.openssl.jcajce.JcaPEMWriter;
import org.bouncycastle.openssl.jcajce.JcaPKCS8Generator;
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.images.builder.Transferable;

/**
 * Runs the connection check in the verify-full SSL mode against a Redis server that accepts TLS
 * connections only and requires a client certificate.
 */
class RedisSslDestinationTest {

  private static final int REDIS_PORT = 6379;
  private static final int READABLE_BY_ALL = 0644;

  private static GenericContainer<?> redisContainer;
  private static Identity ca;
  private static Identity client;

  @BeforeAll
  static void startTlsRedis() throws Exception {
    ca = Identity.selfSigned("CN=test-ca");
    client = Identity.issuedBy(ca, "CN=test-client");
    final Identity server = Identity.issuedBy(ca, "CN=test-server");
    redisContainer = new GenericContainer<>("redis:6.0")
        .withCopyToContainer(Transferable.of(ca.certificatePem(), READABLE_BY_ALL), "/tls/ca.crt")
        .withCopyToContainer(Transferable.of(server.certificatePem(), READABLE_BY_ALL), "/tls/server.crt")
        .withCopyToContainer(Transferable.of(server.keyPem(), READABLE_BY_ALL), "/tls/server.key")
        .withCommand(
            "redis-server",
            "--port", "0",
            "--tls-port", String.valueOf(REDIS_PORT),
            "--tls-ca-cert-file", "/tls/ca.crt",
            "--tls-cert-file", "/tls/server.crt",
            "--tls-key-file", "/tls/server.key",
            "--tls-auth-clients", "yes")
        .withExposedPorts(REDIS_PORT);
    redisContainer.start();
  }

  @AfterAll
  static void stopTlsRedis() {
    redisContainer.stop();
  }

  @Test
  void checkSucceedsWithPasswordThatContainsSpacesAndQuotes() throws Exception {
    final JsonNode config = verifyFullConfig(client, "two words -name \"other\"");

    final AirbyteConnectionStatus status = new RedisDestination().check(config);

    assertThat(status.getStatus()).isEqualTo(AirbyteConnectionStatus.Status.SUCCEEDED);
  }

  @Test
  void checkSucceedsWithoutPassword() throws Exception {
    final JsonNode config = verifyFullConfig(client, null);

    final AirbyteConnectionStatus status = new RedisDestination().check(config);

    assertThat(status.getStatus()).isEqualTo(AirbyteConnectionStatus.Status.SUCCEEDED);
  }

  @Test
  void checkFailsWithClientCertificateFromAnotherCa() throws Exception {
    final Identity otherClient = Identity.issuedBy(Identity.selfSigned("CN=other-ca"), "CN=other-client");
    final JsonNode config = verifyFullConfig(otherClient, "password");

    final AirbyteConnectionStatus status = new RedisDestination().check(config);

    assertThat(status.getStatus()).isEqualTo(AirbyteConnectionStatus.Status.FAILED);
  }

  private static JsonNode verifyFullConfig(final Identity clientIdentity, final String clientKeyPassword) throws Exception {
    final ImmutableMap.Builder<Object, Object> sslMode = ImmutableMap.builder()
        .put("mode", "verify-full")
        .put("ca_certificate", ca.certificatePem())
        .put("client_certificate", clientIdentity.certificatePem())
        .put("client_key", clientIdentity.keyPem());
    if (clientKeyPassword != null) {
      sslMode.put("client_key_password", clientKeyPassword);
    }
    return Jsons.jsonNode(ImmutableMap.builder()
        .put("host", redisContainer.getHost())
        .put("port", redisContainer.getMappedPort(REDIS_PORT))
        .put("username", "default")
        .put("password", "pw")
        .put("cache_type", "hash")
        .put("ssl", true)
        .put("ssl_mode", sslMode.build())
        .build());
  }

  private record Identity(KeyPair keys, X509Certificate certificate) {

    static Identity selfSigned(final String name) throws Exception {
      final KeyPair keys = newKeyPair();
      return new Identity(keys, certificate(name, keys, name, keys, true));
    }

    static Identity issuedBy(final Identity issuer, final String name) throws Exception {
      final KeyPair keys = newKeyPair();
      return new Identity(keys, certificate(name, keys, issuer.certificate.getSubjectX500Principal().getName(), issuer.keys, false));
    }

    String certificatePem() throws Exception {
      return pem(certificate);
    }

    String keyPem() throws Exception {
      return pem(new JcaPKCS8Generator(keys.getPrivate(), null));
    }

    private static KeyPair newKeyPair() throws Exception {
      final KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
      generator.initialize(2048);
      return generator.generateKeyPair();
    }

    private static X509Certificate certificate(final String subject,
                                               final KeyPair subjectKeys,
                                               final String issuer,
                                               final KeyPair issuerKeys,
                                               final boolean isCa)
        throws Exception {
      final Instant now = Instant.now();
      final JcaX509v3CertificateBuilder builder = new JcaX509v3CertificateBuilder(
          new X500Principal(issuer),
          new BigInteger(64, new SecureRandom()),
          Date.from(now.minus(1, ChronoUnit.DAYS)),
          Date.from(now.plus(1, ChronoUnit.DAYS)),
          new X500Principal(subject),
          subjectKeys.getPublic());
      builder.addExtension(Extension.basicConstraints, true, new BasicConstraints(isCa));
      return new JcaX509CertificateConverter()
          .getCertificate(builder.build(new JcaContentSignerBuilder("SHA256withRSA").build(issuerKeys.getPrivate())));
    }

    private static String pem(final Object value) throws Exception {
      final StringWriter writer = new StringWriter();
      try (final JcaPEMWriter pemWriter = new JcaPEMWriter(writer)) {
        pemWriter.writeObject(value);
      }
      return writer.toString();
    }

  }

}
