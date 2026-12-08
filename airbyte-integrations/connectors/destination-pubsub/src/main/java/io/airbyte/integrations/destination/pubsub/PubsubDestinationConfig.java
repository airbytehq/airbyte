/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */

package io.airbyte.integrations.destination.pubsub;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.google.api.gax.batching.BatchingSettings;
import com.google.auth.oauth2.ServiceAccountCredentials;
import com.google.common.base.Charsets;
import com.google.common.base.Function;
import com.google.pubsub.v1.TopicName;
import io.airbyte.commons.exceptions.ConfigErrorException;
import io.airbyte.commons.json.Jsons;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.URI;
import java.util.Set;
import org.threeten.bp.Duration;

public class PubsubDestinationConfig {

  private static final String GOOGLE_TOKEN_ENDPOINT = "https://oauth2.googleapis.com/token";
  private static final Set<String> GOOGLE_TOKEN_ENDPOINTS = Set.of(GOOGLE_TOKEN_ENDPOINT, "https://accounts.google.com/o/oauth2/token");

  static final String CONFIG_TOPIC_ID = "topic_id";
  static final String CONFIG_PROJECT_ID = "project_id";
  static final String CONFIG_CREDS = "credentials_json";
  static final String CONFIG_ORDERING_ENABLED = "ordering_enabled";
  static final String CONFIG_BATCHING_ENABLED = "batching_enabled";
  static final String CONFIG_BATCHING_DELAY_THRESHOLD = "batching_delay_threshold";
  static final String CONFIG_BATCHING_ELEMENT_COUNT_THRESHOLD = "batching_element_count_threshold";
  static final String CONFIG_BATCHING_REQUEST_BYTES_THRESHOLD = "batching_request_bytes_threshold";
  private final TopicName topic;
  private final ServiceAccountCredentials credentials;
  private final boolean orderingEnabled;
  private final BatchingSettings batchingSettings;

  private PubsubDestinationConfig(TopicName topic,
                                  ServiceAccountCredentials credentials,
                                  boolean orderingEnabled,
                                  BatchingSettings batchingSettings) {
    this.topic = topic;
    this.credentials = credentials;
    this.orderingEnabled = orderingEnabled;
    this.batchingSettings = batchingSettings;
  }

  public static PubsubDestinationConfig fromJsonNode(final JsonNode config) throws IOException {
    final String projectId = config.get(CONFIG_PROJECT_ID).asText();
    final String topicName = config.get(CONFIG_TOPIC_ID).asText();
    final TopicName topic = TopicName.of(projectId, topicName);
    final ServiceAccountCredentials credentials = serviceAccountCredentials(config.get(CONFIG_CREDS));

    final boolean orderingEnabled = config.get(CONFIG_ORDERING_ENABLED).asBoolean();

    final var batchingSetting = BatchingSettings.newBuilder()
        .setIsEnabled(config.get(CONFIG_BATCHING_ENABLED).asBoolean())
        .setDelayThreshold(Duration.ofMillis(getOrDefault(config, CONFIG_BATCHING_DELAY_THRESHOLD, JsonNode::asLong, 1L)))
        .setRequestByteThreshold(getOrDefault(config, CONFIG_BATCHING_REQUEST_BYTES_THRESHOLD, JsonNode::asLong, 1L))
        .setElementCountThreshold(getOrDefault(config, CONFIG_BATCHING_ELEMENT_COUNT_THRESHOLD, JsonNode::asLong, 1L))
        .build();

    return new PubsubDestinationConfig(topic, credentials, orderingEnabled, batchingSetting);
  }

  /**
   * Loads a service account key with Google's fixed token endpoint. Parser errors omit their causes
   * because they can include key contents.
   */
  private static ServiceAccountCredentials serviceAccountCredentials(final JsonNode configuredKey) {
    final JsonNode key;
    try {
      key = configuredKey != null && configuredKey.isObject()
          ? configuredKey
          : new ObjectMapper().reader().with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
              .readTree(configuredKey == null ? new byte[0] : configuredKey.asText().getBytes(Charsets.UTF_8));
    } catch (final IOException | IllegalArgumentException e) {
      throw new ConfigErrorException("Invalid 'credentials_json'.");
    }
    if (key == null || !key.isObject()) {
      throw new ConfigErrorException("Invalid 'credentials_json'.");
    }
    if (!key.path("type").isTextual() || !key.path("type").asText().equals("service_account")) {
      throw new ConfigErrorException("Invalid 'type' in 'credentials_json'.");
    }
    final JsonNode tokenUri = key.get("token_uri");
    if (tokenUri != null && (!tokenUri.isTextual() || !GOOGLE_TOKEN_ENDPOINTS.contains(tokenUri.asText()))) {
      throw new ConfigErrorException("Invalid 'token_uri' in 'credentials_json'.");
    }
    final JsonNode universeDomain = key.get("universe_domain");
    if (universeDomain != null && (!universeDomain.isTextual()
        || (!universeDomain.asText().trim().isEmpty() && !universeDomain.asText().equals("googleapis.com")))) {
      throw new ConfigErrorException("Invalid 'universe_domain' in 'credentials_json'.");
    }
    try {
      return ServiceAccountCredentials.fromStream(new ByteArrayInputStream(Jsons.serialize(key).getBytes(Charsets.UTF_8)))
          .toBuilder().setTokenServerUri(URI.create(GOOGLE_TOKEN_ENDPOINT)).build();
    } catch (final IOException | IllegalArgumentException | ClassCastException e) {
      throw new ConfigErrorException("Invalid 'credentials_json'.");
    }
  }

  private static <T> T getOrDefault(JsonNode node, String key, Function<JsonNode, T> consumer, T defaultValue) {
    var value = node.get(key);
    if (value != null) {
      return consumer.apply(value);
    } else {
      return defaultValue;
    }
  }

  public BatchingSettings getBatchingSettings() {
    return batchingSettings;
  }

  public boolean isOrderingEnabled() {
    return orderingEnabled;
  }

  public ServiceAccountCredentials getCredentials() {
    return credentials;
  }

  public TopicName getTopic() {
    return topic;
  }

}
