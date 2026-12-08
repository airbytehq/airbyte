/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */

package io.airbyte.integrations.source.kafka;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.airbyte.cdk.integrations.BaseConnector;
import io.airbyte.cdk.integrations.base.IntegrationRunner;
import io.airbyte.cdk.integrations.base.Source;
import io.airbyte.commons.exceptions.ConfigErrorException;
import io.airbyte.commons.features.EnvVariableFeatureFlags;
import io.airbyte.commons.features.FeatureFlags;
import io.airbyte.commons.util.AutoCloseableIterator;
import io.airbyte.integrations.source.kafka.format.KafkaFormat;
import io.airbyte.protocol.models.v0.AirbyteCatalog;
import io.airbyte.protocol.models.v0.AirbyteConnectionStatus;
import io.airbyte.protocol.models.v0.AirbyteConnectionStatus.Status;
import io.airbyte.protocol.models.v0.AirbyteMessage;
import io.airbyte.protocol.models.v0.AirbyteStream;
import io.airbyte.protocol.models.v0.ConfiguredAirbyteCatalog;
import io.airbyte.protocol.models.v0.ConnectorSpecification;
import java.net.InetAddress;
import java.util.Iterator;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class KafkaSource extends BaseConnector implements Source {

  private static final Logger LOGGER = LoggerFactory.getLogger(KafkaSource.class);
  private final FeatureFlags featureFlags;
  private final CloudSecurity.AddressResolver addressResolver;

  public KafkaSource() {
    this(new EnvVariableFeatureFlags());
  }

  KafkaSource(final FeatureFlags featureFlags) {
    this(featureFlags, InetAddress::getAllByName);
  }

  KafkaSource(final FeatureFlags featureFlags, final CloudSecurity.AddressResolver addressResolver) {
    this.featureFlags = featureFlags;
    this.addressResolver = addressResolver;
  }

  @Override
  public ConnectorSpecification spec() throws Exception {
    final ConnectorSpecification spec = super.spec();
    if (isCloud()) {
      final ArrayNode protocols = (ArrayNode) spec.getConnectionSpecification().get("properties").get("protocol").get("oneOf");
      final Iterator<JsonNode> options = protocols.elements();
      while (options.hasNext()) {
        if (!"SASL_SSL".equals(options.next().path("properties").path("security_protocol").path("const").asText())) {
          options.remove();
        }
      }
    }
    return spec;
  }

  private boolean isCloud() {
    return "CLOUD".equalsIgnoreCase(featureFlags.deploymentMode());
  }

  /**
   * Returns the config to connect with. On Airbyte Cloud it rejects settings that Cloud does not
   * accept and returns the config with the validated SASL JAAS config.
   */
  private JsonNode validateCloudSecurity(final JsonNode config) {
    if (!isCloud()) {
      return config;
    }
    final JsonNode protocol = config.path("protocol");
    if (!"SASL_SSL".equalsIgnoreCase(protocol.path("security_protocol").asText())) {
      throw new ConfigErrorException("Airbyte Cloud requires TLS for Kafka connections. Set Security Protocol to SASL_SSL.");
    }
    final String mechanism = protocol.path("sasl_mechanism").asText();
    final String jaasConfig = CloudSecurity.saslJaasConfig(mechanism, protocol.path("sasl_jaas_config").asText());
    if ("OAUTHBEARER".equals(mechanism) && !CloudSecurity.isHttpsUrl(protocol.path("oauthbearer_token_endpoint_url").asText())) {
      throw new ConfigErrorException(
          "Airbyte Cloud requires an HTTPS OAuth token endpoint. Set OAuth Bearer Token Endpoint URL to a valid HTTPS URL without credentials or a fragment.");
    }
    final JsonNode messageFormat = config.path("MessageFormat");
    if (MessageFormat.AVRO.name().equalsIgnoreCase(messageFormat.path("deserialization_type").asText())) {
      CloudSecurity.validateSchemaRegistryUrls(messageFormat.path("schema_registry_url").asText(), addressResolver);
    }
    final JsonNode validated = config.deepCopy();
    ((ObjectNode) validated.get("protocol")).put("sasl_jaas_config", jaasConfig);
    return validated;
  }

  @Override
  public AirbyteConnectionStatus check(final JsonNode config) {
    return checkValidated(validateCloudSecurity(config));
  }

  private AirbyteConnectionStatus checkValidated(final JsonNode validated) {
    KafkaFormat kafkaFormat = KafkaFormatFactory.getFormat(validated);
    if (kafkaFormat.isAccessible()) {
      return new AirbyteConnectionStatus().withStatus(Status.SUCCEEDED);
    }
    return new AirbyteConnectionStatus()
        .withStatus(Status.FAILED)
        .withMessage("Could not connect to the Kafka brokers with provided configuration. \n");
  }

  @Override
  public AirbyteCatalog discover(final JsonNode config) {
    KafkaFormat kafkaFormat = KafkaFormatFactory.getFormat(validateCloudSecurity(config));
    final List<AirbyteStream> streams = kafkaFormat.getStreams();
    return new AirbyteCatalog().withStreams(streams);
  }

  @Override
  public AutoCloseableIterator<AirbyteMessage> read(final JsonNode config, final ConfiguredAirbyteCatalog catalog, final JsonNode state)
      throws Exception {
    final JsonNode validated = validateCloudSecurity(config);
    final AirbyteConnectionStatus check = checkValidated(validated);
    if (check.getStatus().equals(AirbyteConnectionStatus.Status.FAILED)) {
      throw new RuntimeException("Unable establish a connection: " + check.getMessage());
    }
    KafkaFormat kafkaFormat = KafkaFormatFactory.getFormat(validated);
    return kafkaFormat.read();
  }

  public static void main(final String[] args) throws Exception {
    final Source source = new KafkaSource();
    LOGGER.info("Starting source: {}", KafkaSource.class);
    new IntegrationRunner(source).run(args);
    LOGGER.info("Completed source: {}", KafkaSource.class);
  }

}
