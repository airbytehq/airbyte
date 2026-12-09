/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.integration.destination.pubsub;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.airbyte.commons.exceptions.ConfigErrorException;
import io.airbyte.commons.json.Jsons;
import io.airbyte.integrations.destination.pubsub.PubsubDestination;
import io.airbyte.integrations.destination.pubsub.PubsubDestinationConfig;
import io.airbyte.protocol.models.v0.AirbyteConnectionStatus.Status;
import io.airbyte.protocol.models.v0.ConfiguredAirbyteCatalog;
import java.net.URI;
import java.security.KeyPairGenerator;
import java.util.Base64;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

class PubsubDestinationConfigTest {

  private static final String TOKEN_URI = "https://oauth2.googleapis.com/token";
  private static final String PRIVATE_KEY = privateKey();

  @ParameterizedTest
  @MethodSource("acceptedFields")
  void normalKeyUsesGoogleTokenEndpoint(final String tokenUri, final String universeDomain, final boolean objectKey) throws Exception {
    final ObjectNode key = normalKey();
    if (tokenUri != null) {
      key.put("token_uri", tokenUri);
    }
    if (universeDomain != null) {
      key.put("universe_domain", universeDomain);
    }
    final var credentials = PubsubDestinationConfig.fromJsonNode(config(key, objectKey)).getCredentials();
    assertEquals(URI.create(TOKEN_URI), credentials.getTokenServerUri());
    assertEquals("test@test-project.iam.gserviceaccount.com", credentials.getClientEmail());
  }

  @Test
  void stringKeyWithUtf8ByteOrderMarkRemainsAccepted() throws Exception {
    final ObjectNode config = config(normalKey(), false);
    config.put("credentials_json", "\uFEFF" + Jsons.serialize(normalKey()));
    assertEquals(URI.create(TOKEN_URI), PubsubDestinationConfig.fromJsonNode(config).getCredentials().getTokenServerUri());
  }

  @ParameterizedTest
  @MethodSource("invalidFields")
  void invalidFieldsFailBeforeKeyLoading(final String field, final Object value) {
    final ObjectNode key = new ObjectMapper().createObjectNode().put("type", "service_account");
    key.set(field, Jsons.jsonNode(value));
    final var error = assertThrows(ConfigErrorException.class, () -> PubsubDestinationConfig.fromJsonNode(config(key, true)));
    assertEquals("Invalid '" + field + "' in 'credentials_json'.", error.getMessage());
    assertNull(error.getCause());
  }

  @Test
  void checkAndWriteRejectUnsupportedEndpointBeforeClientCreation() throws Exception {
    final ObjectNode key = new ObjectMapper().createObjectNode().put("type", "service_account").put("token_uri",
        "https://example.com/token");
    final var config = config(key, false);
    final var destination = new PubsubDestination();
    final var status = destination.check(config);
    assertEquals(Status.FAILED, status.getStatus());
    assertEquals("Invalid 'token_uri' in 'credentials_json'.", status.getMessage());
    final var error = assertThrows(ConfigErrorException.class,
        () -> destination.getConsumer(config, new ConfiguredAirbyteCatalog(), message -> {}));
    assertEquals(status.getMessage(), error.getMessage());
  }

  @ParameterizedTest
  @MethodSource("invalidJson")
  void invalidKeysDoNotIncludeInputInErrors(final String key) {
    final ObjectNode config = config(normalKey(), false);
    config.put("credentials_json", key);
    final var error = assertThrows(ConfigErrorException.class, () -> PubsubDestinationConfig.fromJsonNode(config));
    assertEquals("Invalid 'credentials_json'.", error.getMessage());
    assertNull(error.getCause());
  }

  private static Stream<String> invalidJson() {
    return Stream.of("{private-data", "[]", "null", "", "{} {}", "{\"type\":\"service_account\"}");
  }

  private static Stream<Arguments> acceptedFields() {
    return Stream.of(null, TOKEN_URI, "https://accounts.google.com/o/oauth2/token")
        .flatMap(tokenUri -> Stream.of(null, "googleapis.com", "", " ", "\t", "\u0000\u001f")
            .flatMap(domain -> Stream.of(true, false).map(objectKey -> Arguments.of(tokenUri, domain, objectKey))));
  }

  private static Stream<Arguments> invalidFields() {
    final var types =
        Stream.of(null, "", "authorized_user", "external_account", "impersonated_service_account", "SERVICE_ACCOUNT", true, 123, List.of());
    final var tokens = Stream.of(null, "", " ", "\t", "https://example.com/token", "https://oauth2.googleapis.com/token/",
        "https://oauth2.googleapis.com/token?x=1", "https://oauth2.googleapis.com/token#fragment", "https://oauth2.googleapis.com:443/token",
        URI.create("http" + "://oauth2.googleapis.com/token").toString(), "https://OAUTH2.GOOGLEAPIS.COM/token", true, 123, List.of());
    final var domains =
        Stream.of(null, "example.com", "GOOGLEAPIS.COM", " googleapis.com", "googleapis.com.", "\u00a0", "\u2003", true, 123, List.of());
    return Stream.concat(Stream.concat(types.map(value -> Arguments.of("type", value)), tokens.map(value -> Arguments.of("token_uri", value))),
        domains.map(value -> Arguments.of("universe_domain", value)));
  }

  private static ObjectNode config(final ObjectNode key, final boolean objectKey) {
    final ObjectNode config =
        new ObjectMapper().createObjectNode().put("project_id", "test-project").put("topic_id", "test-topic")
            .put("ordering_enabled", false).put("batching_enabled", false);
    if (objectKey) {
      config.set("credentials_json", key);
    } else {
      config.put("credentials_json", Jsons.serialize(key));
    }
    return config;
  }

  private static ObjectNode normalKey() {
    return new ObjectMapper().createObjectNode().put("type", "service_account").put("project_id", "test-project")
        .put("client_id", "123")
        .put("client_email", "test@test-project.iam.gserviceaccount.com").put("private_key_id", "test-key").put("private_key", PRIVATE_KEY);
  }

  private static String privateKey() {
    try {
      final var generator = KeyPairGenerator.getInstance("RSA");
      generator.initialize(2048);
      return "-----BEGIN PRIVATE KEY-----\n"
          + Base64.getMimeEncoder(64, new byte[] {'\n'}).encodeToString(generator.generateKeyPair().getPrivate().getEncoded())
          + "\n-----END PRIVATE KEY-----\n";
    } catch (final Exception e) {
      throw new IllegalStateException(e);
    }
  }

}
