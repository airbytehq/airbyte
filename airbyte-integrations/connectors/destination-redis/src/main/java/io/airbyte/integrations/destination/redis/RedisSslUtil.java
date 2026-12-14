/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */

package io.airbyte.integrations.destination.redis;

import static io.airbyte.integrations.destination.redis.RedisSslUtil.SslMode.VERIFY_IDENTITY;

import com.fasterxml.jackson.databind.JsonNode;
import io.airbyte.commons.exceptions.ConfigErrorException;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyStore;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.Signature;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.security.interfaces.RSAKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManagerFactory;
import org.apache.commons.lang3.RandomStringUtils;
import org.bouncycastle.asn1.pkcs.PrivateKeyInfo;
import org.bouncycastle.cert.X509CertificateHolder;
import org.bouncycastle.openssl.PEMEncryptedKeyPair;
import org.bouncycastle.openssl.PEMKeyPair;
import org.bouncycastle.openssl.PEMParser;
import org.bouncycastle.openssl.X509TrustedCertificateBlock;
import org.bouncycastle.pkcs.PKCS8EncryptedPrivateKeyInfo;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class RedisSslUtil {

  private static final Logger LOGGER = LoggerFactory.getLogger(RedisSslUtil.class);

  public static final String PARAM_CLIENT_CERTIFICATE = "client_certificate";
  public static final String PARAM_CLIENT_KEY = "client_key";
  public static final String PARAM_CA_CERTIFICATE = "ca_certificate";
  public static final String PARAM_CLIENT_KEY_PASSWORD = "client_key_password";
  public static final String PARAM_SSL_MODE = "mode";
  public static final String PARAM_SSL_MODE_VERIFY_FULL = "verify-full";
  public static final String PARAM_SSL = "ssl";

  static final String MISSING_CERTIFICATE_FIELD_MESSAGE =
      "The verify-full SSL mode requires a CA certificate, a client certificate and a client key.";
  static final String INVALID_CA_CERTIFICATE_MESSAGE = "The CA certificate is not a valid PEM certificate.";
  static final String INVALID_CLIENT_CERTIFICATE_MESSAGE = "The client certificate is not a valid PEM certificate.";
  static final String INVALID_CLIENT_KEY_MESSAGE = "The client key is not a valid PEM private key.";
  static final String ENCRYPTED_CLIENT_KEY_MESSAGE = "The client key is encrypted. Provide a private key without a passphrase.";
  static final String CLIENT_KEY_MISMATCH_MESSAGE = "The client certificate does not match the client key.";
  static final String KEY_STORE_FAILURE_MESSAGE = "Could not build the SSL key store from the provided certificates.";

  private static final String CLIENT_KEY_ALIAS = "redis-client";
  private static final String CA_ALIAS_PREFIX = "redis-ca-";
  // A JKS key store accepts every character in the key password. A PKCS12 key store accepts
  // printable ASCII only.
  private static final String KEY_STORE_TYPE = "JKS";

  /**
   * Builds the socket factory for the verify-full SSL mode from the PEM values in the config.
   *
   * The key store and the trust store exist only in memory. The certificates, the key and the key
   * password are never written to disk or passed to another process.
   *
   * @param sslModeConfig json ssl mode config
   * @return the socket factory, or empty when the mode needs no certificates
   */
  public static Optional<SSLSocketFactory> createSslSocketFactory(final JsonNode sslModeConfig) {
    if (getSslVerifyMode(sslModeConfig) != VERIFY_IDENTITY) {
      return Optional.empty();
    }
    LOGGER.info("Preparing ssl certificates for {} mode", PARAM_SSL_MODE_VERIFY_FULL);
    final char[] clientKeyPassword = getOrGeneratePassword(sslModeConfig).toCharArray();
    final KeyStore keyStore = buildKeyStore(
        requiredText(sslModeConfig, PARAM_CLIENT_CERTIFICATE),
        requiredText(sslModeConfig, PARAM_CLIENT_KEY),
        clientKeyPassword);
    final KeyStore trustStore = buildTrustStore(requiredText(sslModeConfig, PARAM_CA_CERTIFICATE));
    try {
      final KeyManagerFactory keyManagerFactory = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
      keyManagerFactory.init(keyStore, clientKeyPassword);
      final TrustManagerFactory trustManagerFactory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
      trustManagerFactory.init(trustStore);
      final SSLContext sslContext = SSLContext.getInstance("TLS");
      sslContext.init(keyManagerFactory.getKeyManagers(), trustManagerFactory.getTrustManagers(), null);
      return Optional.of(sslContext.getSocketFactory());
    } catch (final GeneralSecurityException e) {
      throw new ConfigErrorException(KEY_STORE_FAILURE_MESSAGE, e);
    }
  }

  /**
   * Builds a key store that holds the client key and its certificate chain.
   *
   * The client certificate field can hold several certificates in any order. The certificate that
   * matches the key comes first, then each issuer that the field contains.
   */
  static KeyStore buildKeyStore(final String clientCertificate, final String clientKey, final char[] clientKeyPassword) {
    final List<X509Certificate> certificates = parseCertificates(clientCertificate, INVALID_CLIENT_CERTIFICATE_MESSAGE);
    final PrivateKey privateKey = parsePrivateKey(clientKey);
    final X509Certificate[] chain = buildChain(privateKey, certificates);
    try {
      final KeyStore keyStore = KeyStore.getInstance(KEY_STORE_TYPE);
      keyStore.load(null, null);
      keyStore.setKeyEntry(CLIENT_KEY_ALIAS, privateKey, clientKeyPassword, chain);
      return keyStore;
    } catch (final GeneralSecurityException | IOException e) {
      throw new ConfigErrorException(KEY_STORE_FAILURE_MESSAGE, e);
    }
  }

  static KeyStore buildTrustStore(final String caCertificate) {
    final List<X509Certificate> certificates = parseCertificates(caCertificate, INVALID_CA_CERTIFICATE_MESSAGE);
    try {
      final KeyStore trustStore = KeyStore.getInstance(KeyStore.getDefaultType());
      trustStore.load(null, null);
      for (int i = 0; i < certificates.size(); i++) {
        trustStore.setCertificateEntry(CA_ALIAS_PREFIX + i, certificates.get(i));
      }
      return trustStore;
    } catch (final GeneralSecurityException | IOException e) {
      throw new ConfigErrorException(KEY_STORE_FAILURE_MESSAGE, e);
    }
  }

  private static String requiredText(final JsonNode sslModeConfig, final String field) {
    if (!sslModeConfig.hasNonNull(field) || sslModeConfig.get(field).asText().isBlank()) {
      throw new ConfigErrorException(MISSING_CERTIFICATE_FIELD_MESSAGE);
    }
    return sslModeConfig.get(field).asText();
  }

  /**
   * Generate random pass if key pass param is empty
   *
   * @param sslModeConfig json ssl mode config
   * @return client key password
   */
  private static String getOrGeneratePassword(final JsonNode sslModeConfig) {
    final String clientKeyPassword;
    if (sslModeConfig.has(PARAM_CLIENT_KEY_PASSWORD) && !sslModeConfig.get(PARAM_CLIENT_KEY_PASSWORD).asText().isEmpty()) {
      clientKeyPassword = sslModeConfig.get(PARAM_CLIENT_KEY_PASSWORD).asText();
    } else {
      clientKeyPassword = RandomStringUtils.randomAlphanumeric(10);
    }
    return clientKeyPassword;
  }

  // The error messages are constants and the parser exceptions are dropped, so that no part of a
  // certificate or key reaches the logs.
  private static List<X509Certificate> parseCertificates(final String pem, final String errorMessage) {
    final List<X509Certificate> certificates = new ArrayList<>();
    try (final PEMParser parser = new PEMParser(new StringReader(pem))) {
      final CertificateFactory certificateFactory = CertificateFactory.getInstance("X.509");
      Object pemObject;
      while ((pemObject = parser.readObject()) != null) {
        final X509CertificateHolder holder;
        if (pemObject instanceof X509CertificateHolder) {
          holder = (X509CertificateHolder) pemObject;
        } else if (pemObject instanceof X509TrustedCertificateBlock) {
          holder = ((X509TrustedCertificateBlock) pemObject).getCertificateHolder();
        } else {
          continue;
        }
        certificates.add((X509Certificate) certificateFactory.generateCertificate(new ByteArrayInputStream(holder.getEncoded())));
      }
    } catch (final GeneralSecurityException | IOException | RuntimeException e) {
      throw new ConfigErrorException(errorMessage);
    }
    if (certificates.isEmpty()) {
      throw new ConfigErrorException(errorMessage);
    }
    return certificates;
  }

  private static PrivateKey parsePrivateKey(final String pem) {
    try (final PEMParser parser = new PEMParser(new StringReader(pem))) {
      Object pemObject;
      while ((pemObject = parser.readObject()) != null) {
        if (pemObject instanceof PEMEncryptedKeyPair || pemObject instanceof PKCS8EncryptedPrivateKeyInfo) {
          throw new ConfigErrorException(ENCRYPTED_CLIENT_KEY_MESSAGE);
        }
        final PrivateKeyInfo privateKeyInfo;
        if (pemObject instanceof PEMKeyPair) {
          privateKeyInfo = ((PEMKeyPair) pemObject).getPrivateKeyInfo();
        } else if (pemObject instanceof PrivateKeyInfo) {
          privateKeyInfo = (PrivateKeyInfo) pemObject;
        } else {
          continue;
        }
        // The JDK key factories accept the algorithm object identifier as the algorithm name.
        final String algorithm = privateKeyInfo.getPrivateKeyAlgorithm().getAlgorithm().getId();
        return KeyFactory.getInstance(algorithm).generatePrivate(new PKCS8EncodedKeySpec(privateKeyInfo.getEncoded()));
      }
    } catch (final GeneralSecurityException | IOException e) {
      throw new ConfigErrorException(INVALID_CLIENT_KEY_MESSAGE);
    } catch (final ConfigErrorException e) {
      throw e;
    } catch (final RuntimeException e) {
      throw new ConfigErrorException(INVALID_CLIENT_KEY_MESSAGE);
    }
    throw new ConfigErrorException(INVALID_CLIENT_KEY_MESSAGE);
  }

  private static X509Certificate[] buildChain(final PrivateKey privateKey, final List<X509Certificate> certificates) {
    final List<X509Certificate> remaining = new ArrayList<>(certificates);
    X509Certificate current = remaining.stream()
        .filter(certificate -> matches(privateKey, certificate.getPublicKey(), certificates.size() == 1))
        .findFirst()
        .orElseThrow(() -> new ConfigErrorException(CLIENT_KEY_MISMATCH_MESSAGE));
    final List<X509Certificate> chain = new ArrayList<>();
    while (current != null) {
      chain.add(current);
      remaining.remove(current);
      final X509Certificate issued = current;
      current = remaining.stream()
          .filter(certificate -> isIssuerOf(certificate, issued))
          .findFirst()
          .orElse(null);
    }
    return chain.toArray(new X509Certificate[0]);
  }

  // Two certificates can have the same subject name and different keys, for example after a CA
  // renewal, so the name is not enough to identify the issuer.
  private static boolean isIssuerOf(final X509Certificate candidate, final X509Certificate issued) {
    if (!candidate.getSubjectX500Principal().equals(issued.getIssuerX500Principal())) {
      return false;
    }
    try {
      issued.verify(candidate.getPublicKey());
      return true;
    } catch (final GeneralSecurityException | RuntimeException e) {
      return false;
    }
  }

  /**
   * Tells if the public key belongs to the private key.
   *
   * <ul>
   * <li>RSA keys, with any padding scheme, match when they have the same modulus.</li>
   * <li>EC, DSA and EdDSA keys match when the public key verifies a signature of the private
   * key.</li>
   * <li>Any other key type cannot be checked. It matches only when the client certificate field holds
   * one certificate, and that certificate has the same key algorithm.</li>
   * </ul>
   */
  private static boolean matches(final PrivateKey privateKey, final PublicKey publicKey, final boolean isOnlyCertificate) {
    if (privateKey instanceof RSAKey) {
      return publicKey instanceof RSAKey && ((RSAKey) privateKey).getModulus().equals(((RSAKey) publicKey).getModulus());
    }
    final String signatureAlgorithm;
    switch (privateKey.getAlgorithm()) {
      case "EC":
        signatureAlgorithm = "SHA256withECDSA";
        break;
      case "DSA":
        signatureAlgorithm = "SHA256withDSA";
        break;
      case "EdDSA":
      case "Ed25519":
      case "Ed448":
        signatureAlgorithm = "EdDSA";
        break;
      default:
        return isOnlyCertificate && privateKey.getAlgorithm().equals(publicKey.getAlgorithm());
    }
    try {
      final byte[] message = "destination-redis".getBytes(StandardCharsets.UTF_8);
      final Signature signer = Signature.getInstance(signatureAlgorithm);
      signer.initSign(privateKey);
      signer.update(message);
      final byte[] signature = signer.sign();
      final Signature verifier = Signature.getInstance(signatureAlgorithm);
      verifier.initVerify(publicKey);
      verifier.update(message);
      return verifier.verify(signature);
    } catch (final GeneralSecurityException | RuntimeException e) {
      return false;
    }
  }

  public static boolean isSsl(JsonNode jsonConfig) {
    return jsonConfig.has(PARAM_SSL) && jsonConfig.get(PARAM_SSL).asBoolean();
  }

  private static SslMode getSslVerifyMode(JsonNode sslModeParam) {
    return SslMode.bySpec(sslModeParam.get(PARAM_SSL_MODE).asText()).orElseThrow(() -> new IllegalArgumentException("unexpected ssl mode"));
  }

  public enum SslMode {

    DISABLED("disable"),
    VERIFY_IDENTITY("verify-full");

    public final List<String> spec;

    SslMode(final String... spec) {
      this.spec = Arrays.asList(spec);
    }

    public static Optional<SslMode> bySpec(final String spec) {
      return Arrays.stream(SslMode.values())
          .filter(sslMode -> sslMode.spec.contains(spec))
          .findFirst();
    }

  }

}
