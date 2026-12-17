/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */

package io.airbyte.integrations.destination.redis;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.airbyte.commons.exceptions.ConfigErrorException;
import java.io.StringWriter;
import java.math.BigInteger;
import java.net.InetAddress;
import java.net.Socket;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.SecureRandom;
import java.security.cert.Certificate;
import java.security.cert.X509Certificate;
import java.security.interfaces.ECPrivateKey;
import java.security.spec.ECGenParameterSpec;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Date;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLHandshakeException;
import javax.net.ssl.SSLServerSocket;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManagerFactory;
import javax.security.auth.x500.X500Principal;
import org.bouncycastle.asn1.sec.SECObjectIdentifiers;
import org.bouncycastle.asn1.x509.BasicConstraints;
import org.bouncycastle.asn1.x509.Extension;
import org.bouncycastle.asn1.x9.X962Parameters;
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter;
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder;
import org.bouncycastle.jce.provider.BouncyCastleProvider;
import org.bouncycastle.openssl.PKCS8Generator;
import org.bouncycastle.openssl.jcajce.JcaPEMWriter;
import org.bouncycastle.openssl.jcajce.JcaPKCS8Generator;
import org.bouncycastle.openssl.jcajce.JceOpenSSLPKCS8EncryptorBuilder;
import org.bouncycastle.openssl.jcajce.JcePEMEncryptorBuilder;
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder;
import org.bouncycastle.util.io.pem.PemObject;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

class RedisSslUtilTest {

  private static final ObjectMapper MAPPER = new ObjectMapper();
  private static final char[] PASSWORD = "store-password".toCharArray();
  // The object identifier of the prime256v1 curve, as "openssl ecparam -genkey" writes it before the
  // key.
  private static final String EC_PARAMETERS_BLOCK = "-----BEGIN EC PARAMETERS-----\nBggqhkjOPQMBBw==\n-----END EC PARAMETERS-----\n";

  private static KeyPair caKeys;
  private static X509Certificate caCertificate;
  private static KeyPair clientKeys;
  private static X509Certificate clientCertificate;
  private static KeyPair ecClientKeys;
  private static X509Certificate ecClientCertificate;
  private static KeyPair serverKeys;
  private static X509Certificate serverCertificate;

  @BeforeAll
  static void generateCertificates() throws Exception {
    caKeys = rsaKeyPair();
    caCertificate = certificate("CN=test-ca", caKeys.getPublic(), "CN=test-ca", caKeys.getPrivate(), true);
    clientKeys = rsaKeyPair();
    clientCertificate = certificate("CN=test-client", clientKeys.getPublic(), "CN=test-ca", caKeys.getPrivate(), false);
    final KeyPairGenerator ecGenerator = KeyPairGenerator.getInstance("EC");
    ecGenerator.initialize(new ECGenParameterSpec("secp256r1"));
    ecClientKeys = ecGenerator.generateKeyPair();
    ecClientCertificate = certificate("CN=test-ec-client", ecClientKeys.getPublic(), "CN=test-ca", caKeys.getPrivate(), false);
    serverKeys = rsaKeyPair();
    serverCertificate = certificate("CN=test-server", serverKeys.getPublic(), "CN=test-ca", caKeys.getPrivate(), false);
  }

  static Stream<String> passwords() {
    return Stream.of(
        "plain",
        "two words",
        "three  words here",
        " leading and trailing space ",
        "-leading-dash",
        "abc -name other",
        "\"double\" and 'single' quotes",
        "back\\slash $VAR `tick` ;|&",
        "tab\tand\nnew line",
        "pässwörd ключ");
  }

  @ParameterizedTest
  @MethodSource("passwords")
  void keyStoreIsProtectedByTheWholePassword(final String password) throws Exception {
    final KeyStore keyStore = RedisSslUtil.buildKeyStore(pem(clientCertificate), pkcs8Pem(clientKeys.getPrivate()), password.toCharArray());

    assertThat(keyStore.size()).isEqualTo(1);
    final String alias = keyStore.aliases().nextElement();
    assertThat(keyStore.getKey(alias, password.toCharArray())).isEqualTo(clientKeys.getPrivate());
    assertThat(keyStore.getCertificateChain(alias)).containsExactly(clientCertificate);
  }

  @ParameterizedTest
  @MethodSource("passwords")
  void socketFactoryCompletesMutualTlsHandshake(final String password) throws Exception {
    final ObjectNode sslMode = verifyFullConfig(pem(caCertificate), pem(clientCertificate), pkcs8Pem(clientKeys.getPrivate()));
    sslMode.put(RedisSslUtil.PARAM_CLIENT_KEY_PASSWORD, password);

    final SSLSocketFactory socketFactory = RedisSslUtil.createSslSocketFactory(sslMode).orElseThrow();

    assertThat(clientPrincipalSeenByServer(socketFactory)).isEqualTo(clientCertificate.getSubjectX500Principal());
  }

  @Test
  void socketFactoryWorksWithoutPassword() throws Exception {
    final ObjectNode sslMode = verifyFullConfig(pem(caCertificate), pem(clientCertificate), pkcs8Pem(clientKeys.getPrivate()));

    final SSLSocketFactory socketFactory = RedisSslUtil.createSslSocketFactory(sslMode).orElseThrow();

    assertThat(clientPrincipalSeenByServer(socketFactory)).isEqualTo(clientCertificate.getSubjectX500Principal());
  }

  @Test
  void socketFactoryRejectsServerCertificateFromAnotherCa() throws Exception {
    final KeyPair otherCaKeys = rsaKeyPair();
    final KeyPair otherServerKeys = rsaKeyPair();
    final X509Certificate otherServerCertificate =
        certificate("CN=test-server", otherServerKeys.getPublic(), "CN=other-ca", otherCaKeys.getPrivate(), false);
    final ObjectNode sslMode = verifyFullConfig(pem(caCertificate), pem(clientCertificate), pkcs8Pem(clientKeys.getPrivate()));

    final SSLSocketFactory socketFactory = RedisSslUtil.createSslSocketFactory(sslMode).orElseThrow();

    assertThatThrownBy(() -> clientPrincipalSeenByServer(socketFactory, otherServerKeys.getPrivate(), otherServerCertificate))
        .isInstanceOf(SSLHandshakeException.class);
  }

  @Test
  void disableModeHasNoSocketFactory() {
    final ObjectNode sslMode = MAPPER.createObjectNode().put(RedisSslUtil.PARAM_SSL_MODE, "disable");

    assertThat(RedisSslUtil.createSslSocketFactory(sslMode)).isEmpty();
  }

  @Test
  void acceptsPkcs1RsaKey() throws Exception {
    final String pkcs1Key = pem(clientKeys.getPrivate());
    assertThat(pkcs1Key).contains("BEGIN RSA PRIVATE KEY");

    final KeyStore keyStore = RedisSslUtil.buildKeyStore(pem(clientCertificate), pkcs1Key, PASSWORD);

    assertThat(keyStore.getKey(keyStore.aliases().nextElement(), PASSWORD)).isEqualTo(clientKeys.getPrivate());
  }

  @Test
  void acceptsSec1EcKeyAfterEcParametersBlock() throws Exception {
    final org.bouncycastle.asn1.sec.ECPrivateKey sec1Structure = new org.bouncycastle.asn1.sec.ECPrivateKey(
        256,
        ((ECPrivateKey) ecClientKeys.getPrivate()).getS(),
        new X962Parameters(SECObjectIdentifiers.secp256r1));
    final String sec1Key = EC_PARAMETERS_BLOCK + pem(new PemObject("EC PRIVATE KEY", sec1Structure.getEncoded()));
    assertThat(sec1Key).contains("BEGIN EC PRIVATE KEY");

    final KeyStore keyStore = RedisSslUtil.buildKeyStore(pem(ecClientCertificate), sec1Key, PASSWORD);

    // The parsed key has a different encoding from the generated one, so the test compares the
    // private values.
    final ECPrivateKey storedKey = (ECPrivateKey) keyStore.getKey(keyStore.aliases().nextElement(), PASSWORD);
    assertThat(storedKey.getS()).isEqualTo(((ECPrivateKey) ecClientKeys.getPrivate()).getS());
  }

  @Test
  void acceptsPkcs8EcKey() throws Exception {
    final KeyStore keyStore = RedisSslUtil.buildKeyStore(pem(ecClientCertificate), pkcs8Pem(ecClientKeys.getPrivate()), PASSWORD);

    assertThat(keyStore.getKey(keyStore.aliases().nextElement(), PASSWORD)).isEqualTo(ecClientKeys.getPrivate());
  }

  @Test
  void ordersTheChainFromTheClientCertificateToItsIssuer() throws Exception {
    final String issuerFirst = "Bag Attributes\n    friendlyName: ca\n" + pem(caCertificate) + pem(ecClientCertificate) + pem(clientCertificate);

    final KeyStore keyStore = RedisSslUtil.buildKeyStore(issuerFirst, pkcs8Pem(clientKeys.getPrivate()), PASSWORD);

    final Certificate[] chain = keyStore.getCertificateChain(keyStore.aliases().nextElement());
    assertThat(chain).containsExactly(clientCertificate, caCertificate);
  }

  @Test
  void choosesTheIssuerThatSignedTheCertificateAmongIssuersWithTheSameName() throws Exception {
    final KeyPair sameNameCaKeys = rsaKeyPair();
    final X509Certificate sameNameCaCertificate =
        certificate("CN=test-ca", sameNameCaKeys.getPublic(), "CN=test-ca", sameNameCaKeys.getPrivate(), true);
    final String sameNameFirst = pem(sameNameCaCertificate) + pem(clientCertificate) + pem(caCertificate);

    final KeyStore keyStore = RedisSslUtil.buildKeyStore(sameNameFirst, pkcs8Pem(clientKeys.getPrivate()), PASSWORD);

    final Certificate[] chain = keyStore.getCertificateChain(keyStore.aliases().nextElement());
    assertThat(chain).containsExactly(clientCertificate, caCertificate);
  }

  @Test
  void findsTheCertificateOfAnRsassaPssKeyAfterItsIssuer() throws Exception {
    final KeyPairGenerator generator = KeyPairGenerator.getInstance("RSASSA-PSS");
    generator.initialize(2048);
    final KeyPair pssKeys = generator.generateKeyPair();
    final X509Certificate pssCertificate = certificate("CN=test-pss-client", pssKeys.getPublic(), "CN=test-ca", caKeys.getPrivate(), false);

    final KeyStore keyStore =
        RedisSslUtil.buildKeyStore(pem(caCertificate) + pem(pssCertificate), pkcs8Pem(pssKeys.getPrivate()), PASSWORD);

    final Certificate[] chain = keyStore.getCertificateChain(keyStore.aliases().nextElement());
    assertThat(chain).containsExactly(pssCertificate, caCertificate);
  }

  @Test
  void trustStoreHoldsEveryCaCertificate() throws Exception {
    final KeyStore trustStore = RedisSslUtil.buildTrustStore(pem(caCertificate) + pem(serverCertificate));

    assertThat(trustStore.size()).isEqualTo(2);
    assertThat(trustStore.getCertificateAlias(caCertificate)).isNotNull();
    assertThat(trustStore.getCertificateAlias(serverCertificate)).isNotNull();
  }

  @Test
  void rejectsKeyThatDoesNotMatchTheCertificate() throws Exception {
    final String otherKey = pkcs8Pem(serverKeys.getPrivate());

    assertThatThrownBy(() -> RedisSslUtil.buildKeyStore(pem(clientCertificate), otherKey, PASSWORD))
        .isInstanceOf(ConfigErrorException.class)
        .hasMessage(RedisSslUtil.CLIENT_KEY_MISMATCH_MESSAGE)
        .hasNoCause();
  }

  @Test
  void rejectsKeyEncryptedWithOpensslFormat() throws Exception {
    final StringWriter writer = new StringWriter();
    try (final JcaPEMWriter pemWriter = new JcaPEMWriter(writer)) {
      pemWriter.writeObject(clientKeys.getPrivate(),
          new JcePEMEncryptorBuilder("AES-256-CBC").setProvider(new BouncyCastleProvider()).build("passphrase".toCharArray()));
    }

    assertThatThrownBy(() -> RedisSslUtil.buildKeyStore(pem(clientCertificate), writer.toString(), PASSWORD))
        .isInstanceOf(ConfigErrorException.class)
        .hasMessage(RedisSslUtil.ENCRYPTED_CLIENT_KEY_MESSAGE)
        .hasNoCause();
  }

  @Test
  void rejectsKeyEncryptedWithPkcs8Format() throws Exception {
    final JceOpenSSLPKCS8EncryptorBuilder encryptorBuilder = new JceOpenSSLPKCS8EncryptorBuilder(PKCS8Generator.AES_256_CBC)
        .setProvider(new BouncyCastleProvider())
        .setPasssword("passphrase".toCharArray());
    final String encryptedKey = pem(new JcaPKCS8Generator(clientKeys.getPrivate(), encryptorBuilder.build()));
    assertThat(encryptedKey).contains("BEGIN ENCRYPTED PRIVATE KEY");

    assertThatThrownBy(() -> RedisSslUtil.buildKeyStore(pem(clientCertificate), encryptedKey, PASSWORD))
        .isInstanceOf(ConfigErrorException.class)
        .hasMessage(RedisSslUtil.ENCRYPTED_CLIENT_KEY_MESSAGE)
        .hasNoCause();
  }

  static Stream<String> invalidPemValues() {
    return Stream.of(
        "not-a-pem-value",
        "-----BEGIN CERTIFICATE-----\nbm90LWEtY2VydGlmaWNhdGU=\n-----END CERTIFICATE-----\n",
        "-----BEGIN PRIVATE KEY-----\nbm90LWEta2V5\n-----END PRIVATE KEY-----\n",
        "-----BEGIN UNKNOWN BLOCK-----\nbm90LWEta2V5\n-----END UNKNOWN BLOCK-----\n");
  }

  @ParameterizedTest
  @MethodSource("invalidPemValues")
  void rejectsInvalidClientKeyWithoutEchoingIt(final String invalidKey) throws Exception {
    assertThatThrownBy(() -> RedisSslUtil.buildKeyStore(pem(clientCertificate), invalidKey, PASSWORD))
        .isInstanceOf(ConfigErrorException.class)
        .hasMessage(RedisSslUtil.INVALID_CLIENT_KEY_MESSAGE)
        .hasNoCause();
  }

  @ParameterizedTest
  @MethodSource("invalidPemValues")
  void rejectsInvalidClientCertificateWithoutEchoingIt(final String invalidCertificate) throws Exception {
    assertThatThrownBy(() -> RedisSslUtil.buildKeyStore(invalidCertificate, pkcs8Pem(clientKeys.getPrivate()), PASSWORD))
        .isInstanceOf(ConfigErrorException.class)
        .hasMessage(RedisSslUtil.INVALID_CLIENT_CERTIFICATE_MESSAGE)
        .hasNoCause();
  }

  @ParameterizedTest
  @MethodSource("invalidPemValues")
  void rejectsInvalidCaCertificateWithoutEchoingIt(final String invalidCertificate) {
    assertThatThrownBy(() -> RedisSslUtil.buildTrustStore(invalidCertificate))
        .isInstanceOf(ConfigErrorException.class)
        .hasMessage(RedisSslUtil.INVALID_CA_CERTIFICATE_MESSAGE)
        .hasNoCause();
  }

  static Stream<String> requiredFields() {
    return Stream.of(RedisSslUtil.PARAM_CA_CERTIFICATE, RedisSslUtil.PARAM_CLIENT_CERTIFICATE, RedisSslUtil.PARAM_CLIENT_KEY);
  }

  @ParameterizedTest
  @MethodSource("requiredFields")
  void rejectsMissingRequiredField(final String field) throws Exception {
    final ObjectNode sslMode = verifyFullConfig(pem(caCertificate), pem(clientCertificate), pkcs8Pem(clientKeys.getPrivate()));
    sslMode.remove(field);

    assertThatThrownBy(() -> RedisSslUtil.createSslSocketFactory(sslMode))
        .isInstanceOf(ConfigErrorException.class)
        .hasMessage(RedisSslUtil.MISSING_CERTIFICATE_FIELD_MESSAGE);
  }

  @Test
  void connectionFailsWithConfigErrorBeforeAnyNetworkCall() throws Exception {
    final ObjectNode config = MAPPER.createObjectNode();
    // A host name that cannot resolve: reaching the network would raise a different error.
    config.put("host", "redis.invalid");
    config.put("port", 6379);
    config.put("ssl", true);
    config.set("ssl_mode", verifyFullConfig(pem(caCertificate), pem(clientCertificate), "not-a-pem-value"));

    assertThatThrownBy(() -> RedisPoolManager.initConnection(config))
        .isInstanceOf(ConfigErrorException.class)
        .hasMessage(RedisSslUtil.INVALID_CLIENT_KEY_MESSAGE);
  }

  private static ObjectNode verifyFullConfig(final String caCertificatePem, final String clientCertificatePem, final String clientKeyPem) {
    return MAPPER.createObjectNode()
        .put(RedisSslUtil.PARAM_SSL_MODE, RedisSslUtil.PARAM_SSL_MODE_VERIFY_FULL)
        .put(RedisSslUtil.PARAM_CA_CERTIFICATE, caCertificatePem)
        .put(RedisSslUtil.PARAM_CLIENT_CERTIFICATE, clientCertificatePem)
        .put(RedisSslUtil.PARAM_CLIENT_KEY, clientKeyPem);
  }

  /**
   * Starts a local TLS server that requires a client certificate issued by the test CA, connects with
   * the socket factory and returns the client identity that the server authenticated.
   */
  private static X500Principal clientPrincipalSeenByServer(final SSLSocketFactory clientSocketFactory) throws Exception {
    return clientPrincipalSeenByServer(clientSocketFactory, serverKeys.getPrivate(), serverCertificate);
  }

  private static X500Principal clientPrincipalSeenByServer(final SSLSocketFactory clientSocketFactory,
                                                           final PrivateKey serverKey,
                                                           final X509Certificate serverIdentity)
      throws Exception {
    final KeyStore serverKeyStore = KeyStore.getInstance("PKCS12");
    serverKeyStore.load(null, null);
    serverKeyStore.setKeyEntry("server", serverKey, PASSWORD, new Certificate[] {serverIdentity});
    final KeyManagerFactory keyManagerFactory = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
    keyManagerFactory.init(serverKeyStore, PASSWORD);
    final KeyStore serverTrustStore = KeyStore.getInstance("PKCS12");
    serverTrustStore.load(null, null);
    serverTrustStore.setCertificateEntry("ca", caCertificate);
    final TrustManagerFactory trustManagerFactory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
    trustManagerFactory.init(serverTrustStore);
    final SSLContext serverContext = SSLContext.getInstance("TLS");
    serverContext.init(keyManagerFactory.getKeyManagers(), trustManagerFactory.getTrustManagers(), null);

    final InetAddress loopback = InetAddress.getLoopbackAddress();
    try (final SSLServerSocket serverSocket = (SSLServerSocket) serverContext.getServerSocketFactory().createServerSocket(0, 1, loopback)) {
      serverSocket.setNeedClientAuth(true);
      final CompletableFuture<X500Principal> clientPrincipal = CompletableFuture.supplyAsync(() -> {
        try (final SSLSocket accepted = (SSLSocket) serverSocket.accept()) {
          final int received = accepted.getInputStream().read();
          accepted.getOutputStream().write(received);
          accepted.getOutputStream().flush();
          return ((X509Certificate) accepted.getSession().getPeerCertificates()[0]).getSubjectX500Principal();
        } catch (final Exception e) {
          throw new IllegalStateException(e);
        }
      });
      try (final Socket client = clientSocketFactory.createSocket(loopback, serverSocket.getLocalPort())) {
        client.setSoTimeout(10_000);
        client.getOutputStream().write(42);
        client.getOutputStream().flush();
        assertThat(client.getInputStream().read()).isEqualTo(42);
      }
      return clientPrincipal.get(10, TimeUnit.SECONDS);
    }
  }

  private static KeyPair rsaKeyPair() throws Exception {
    final KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
    generator.initialize(2048);
    return generator.generateKeyPair();
  }

  private static X509Certificate certificate(final String subject,
                                             final PublicKey subjectKey,
                                             final String issuer,
                                             final PrivateKey issuerKey,
                                             final boolean isCa)
      throws Exception {
    final Instant now = Instant.now();
    final JcaX509v3CertificateBuilder builder = new JcaX509v3CertificateBuilder(
        new X500Principal(issuer),
        new BigInteger(64, new SecureRandom()),
        Date.from(now.minus(1, ChronoUnit.DAYS)),
        Date.from(now.plus(1, ChronoUnit.DAYS)),
        new X500Principal(subject),
        subjectKey);
    builder.addExtension(Extension.basicConstraints, true, new BasicConstraints(isCa));
    return new JcaX509CertificateConverter().getCertificate(builder.build(new JcaContentSignerBuilder("SHA256withRSA").build(issuerKey)));
  }

  private static String pkcs8Pem(final PrivateKey privateKey) throws Exception {
    final String pem = pem(new JcaPKCS8Generator(privateKey, null));
    assertThat(pem).contains("BEGIN PRIVATE KEY");
    return pem;
  }

  private static String pem(final Object value) throws Exception {
    final StringWriter writer = new StringWriter();
    try (final JcaPEMWriter pemWriter = new JcaPEMWriter(writer)) {
      pemWriter.writeObject(value);
    }
    return writer.toString();
  }

}
