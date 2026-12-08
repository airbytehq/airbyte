/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */

package io.airbyte.integrations.source.kafka;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.airbyte.commons.exceptions.ConfigErrorException;
import io.airbyte.commons.features.FeatureFlags;
import io.airbyte.commons.json.Jsons;
import io.airbyte.commons.resources.MoreResources;
import io.airbyte.integrations.source.kafka.format.AvroFormat;
import io.airbyte.integrations.source.kafka.format.KafkaFormat;
import io.airbyte.protocol.models.v0.AirbyteCatalog;
import io.airbyte.protocol.models.v0.AirbyteConnectionStatus.Status;
import io.airbyte.protocol.models.v0.ConfiguredAirbyteCatalog;
import java.io.IOException;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.List;
import java.util.Map;
import java.util.stream.StreamSupport;
import javax.security.auth.login.AppConfigurationEntry;
import org.apache.kafka.common.config.SaslConfigs;
import org.apache.kafka.common.config.types.Password;
import org.apache.kafka.common.security.JaasContext;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedStatic;

public class KafkaSourceTest {

  private KafkaSource source(final String deployment) {
    final FeatureFlags featureFlags = mock(FeatureFlags.class);
    when(featureFlags.deploymentMode()).thenReturn(deployment);
    return new KafkaSource(featureFlags, KafkaSourceTest::resolve);
  }

  /**
   * Resolves the test host names without a DNS query. Address literals are parsed, not looked up.
   */
  private static InetAddress[] resolve(final String host) throws UnknownHostException {
    return switch (host) {
      case "schema-registry.example", "other.example" -> new InetAddress[] {InetAddress.getByName("8.8.4.4")};
      case "private.example" -> new InetAddress[] {InetAddress.getByName("10.0.0.1")};
      case "mixed.example" -> new InetAddress[] {InetAddress.getByName("8.8.4.4"), InetAddress.getByName("169.254.169.254")};
      case "no-address.example" -> new InetAddress[0];
      case "localhost" -> new InetAddress[] {InetAddress.getLoopbackAddress()};
      default -> {
        if (Character.isDigit(host.charAt(0)) || host.startsWith("[")) {
          yield InetAddress.getAllByName(host);
        }
        throw new UnknownHostException();
      }
    };
  }

  private JsonNode config(final String protocol) {
    return Jsons.jsonNode(java.util.Map.of("protocol", java.util.Map.of("security_protocol", protocol,
        "sasl_mechanism", "PLAIN",
        "sasl_jaas_config", "org.apache.kafka.common.security.plain.PlainLoginModule required username=\"test\" password=\"test\";")));
  }

  @ParameterizedTest
  @ValueSource(strings = {"CLOUD", "cloud"})
  void cloudSpecOnlyAllowsTls(final String deployment) throws Exception {
    final JsonNode protocols = source(deployment).spec().getConnectionSpecification().get("properties").get("protocol").get("oneOf");
    assertEquals(1, protocols.size());
    assertEquals("SASL_SSL", protocols.get(0).get("properties").get("security_protocol").get("const").asText());
    assertTrue(StreamSupport.stream(protocols.get(0).get("properties").get("sasl_mechanism").get("enum").spliterator(), false)
        .anyMatch(mechanism -> "PLAIN".equals(mechanism.asText())));
  }

  @ParameterizedTest
  @NullAndEmptySource
  @ValueSource(strings = {"OSS", "ENTERPRISE"})
  void nonCloudSpecIsUnchanged(final String deployment) throws Exception {
    assertEquals(Jsons.deserialize(MoreResources.readResource("spec.json")).get("connectionSpecification"),
        source(deployment).spec().getConnectionSpecification());
  }

  @ParameterizedTest
  @ValueSource(strings = {"PLAINTEXT", "SASL_PLAINTEXT", "SSL", "", "UNKNOWN"})
  void cloudRejectsInsecureProtocolsBeforeConnecting(final String protocol) {
    final KafkaSource source = source("CLOUD");
    final JsonNode config = config(protocol);
    assertThrows(ConfigErrorException.class, () -> source.check(config));
    assertThrows(ConfigErrorException.class, () -> source.discover(config));
    assertThrows(ConfigErrorException.class, () -> source.read(config, new ConfiguredAirbyteCatalog().withStreams(List.of()), null));
  }

  @Test
  void cloudRejectsMissingProtocol() {
    final KafkaSource source = source("CLOUD");
    final JsonNode config = Jsons.emptyObject();
    assertThrows(ConfigErrorException.class, () -> source.check(config));
    assertThrows(ConfigErrorException.class, () -> source.discover(config));
    assertThrows(ConfigErrorException.class, () -> source.read(config, new ConfiguredAirbyteCatalog().withStreams(List.of()), null));
  }

  @ParameterizedTest
  @NullAndEmptySource
  @ValueSource(strings = {
    "com.sun.security.auth.module.JndiLoginModule required;",
    "com.example.CustomLoginModule required;",
    "org.apache.kafka.common.security.plain.PlainLoginModuleSuffix required;",
    "org.apache.kafka.common.security.plain.PlainLoginModule required; com.example.CustomLoginModule required;",
    "org.apache.kafka.common.security.plain.PlainLoginModule required password=\"sensitive-test-value\"",
    "not valid JAAS sensitive-test-value"
  })
  void cloudRejectsUnsupportedOrInvalidJaasBeforeConnecting(final String jaas) {
    final KafkaSource source = source("CLOUD");
    final JsonNode config = config("SASL_SSL");
    final ObjectNode protocol = (ObjectNode) config.get("protocol");
    if (jaas == null) {
      protocol.remove("sasl_jaas_config");
    } else {
      protocol.put("sasl_jaas_config", jaas);
    }
    try (final MockedStatic<KafkaFormatFactory> factory = mockStatic(KafkaFormatFactory.class)) {
      final ConfigErrorException error = assertThrows(ConfigErrorException.class, () -> source.check(config));
      assertFalse(error.getMessage().contains("sensitive-test-value"));
      assertThrows(ConfigErrorException.class, () -> source.check(config));
      assertThrows(ConfigErrorException.class, () -> source.discover(config));
      assertThrows(ConfigErrorException.class, () -> source.read(config, new ConfiguredAirbyteCatalog().withStreams(List.of()), null));
      factory.verifyNoInteractions();
    }
  }

  @Test
  void ossDoesNotValidateLoginModules() throws Exception {
    final KafkaSource source = source("OSS");
    final JsonNode config = config("SASL_SSL");
    ((ObjectNode) config.get("protocol")).put("sasl_jaas_config", "com.example.CustomLoginModule required;");
    final KafkaFormat format = mock(KafkaFormat.class);
    when(format.isAccessible()).thenReturn(true);
    when(format.getStreams()).thenReturn(List.of());
    try (final MockedStatic<KafkaFormatFactory> factory = mockStatic(KafkaFormatFactory.class)) {
      factory.when(() -> KafkaFormatFactory.getFormat(config)).thenReturn(format);
      assertEquals(Status.SUCCEEDED, source.check(config).getStatus());
      source.discover(config);
      source.read(config, new ConfiguredAirbyteCatalog().withStreams(List.of()), null);
    }
  }

  @ParameterizedTest
  @ValueSource(strings = {"SASL_SSL", "sasl_ssl"})
  void cloudAllowsSecureOperations(final String protocol) throws Exception {
    final KafkaSource source = source("CLOUD");
    final JsonNode config = config(protocol);
    final KafkaFormat format = mock(KafkaFormat.class);
    when(format.isAccessible()).thenReturn(true);
    when(format.getStreams()).thenReturn(List.of());
    try (final MockedStatic<KafkaFormatFactory> factory = mockStatic(KafkaFormatFactory.class)) {
      factory.when(() -> KafkaFormatFactory.getFormat(config)).thenReturn(format);
      assertEquals(Status.SUCCEEDED, source.check(config).getStatus());
      assertEquals(new AirbyteCatalog().withStreams(List.of()), source.discover(config));
      source.read(config, new ConfiguredAirbyteCatalog().withStreams(List.of()), null);
      verify(format).read();
    }
  }

  @ParameterizedTest
  @ValueSource(strings = {"PLAINTEXT", "SASL_PLAINTEXT", "SASL_SSL"})
  void ossAllowsAllExistingProtocols(final String protocol) throws Exception {
    final KafkaSource source = source("OSS");
    final JsonNode config = config(protocol);
    final KafkaFormat format = mock(KafkaFormat.class);
    when(format.isAccessible()).thenReturn(true);
    when(format.getStreams()).thenReturn(List.of());
    try (final MockedStatic<KafkaFormatFactory> factory = mockStatic(KafkaFormatFactory.class)) {
      factory.when(() -> KafkaFormatFactory.getFormat(config)).thenReturn(format);
      assertEquals(Status.SUCCEEDED, source.check(config).getStatus());
      source.discover(config);
      source.read(config, new ConfiguredAirbyteCatalog().withStreams(List.of()), null);
      verify(format).read();
    }
  }

  @Test
  public void testAvroformat() throws IOException {
    final JsonNode configJson = Jsons.deserialize(MoreResources.readResource("test_config.json"));
    final KafkaFormat kafkaFormat = KafkaFormatFactory.getFormat(configJson);
    assertInstanceOf(AvroFormat.class, kafkaFormat);
  }

  @ParameterizedTest
  @NullAndEmptySource
  @ValueSource(strings = {"http://identity.example/token", "file:/tmp/token", "not a URL",
    "https://user:password@identity.example/token", "https://identity.example/token#fragment"})
  void cloudRejectsUnsafeOAuthTokenEndpoints(final String endpoint) {
    final KafkaSource source = source("CLOUD");
    final JsonNode config = config("SASL_SSL");
    final ObjectNode protocol = (ObjectNode) config.get("protocol");
    protocol.put("sasl_mechanism", "OAUTHBEARER");
    protocol.put("oauthbearer_token_endpoint_url", endpoint);
    try (final MockedStatic<KafkaFormatFactory> factory = mockStatic(KafkaFormatFactory.class)) {
      assertThrows(ConfigErrorException.class, () -> source.check(config));
      assertThrows(ConfigErrorException.class, () -> source.discover(config));
      assertThrows(ConfigErrorException.class, () -> source.read(config, new ConfiguredAirbyteCatalog().withStreams(List.of()), null));
      factory.verifyNoInteractions();
    }
  }

  @ParameterizedTest
  @CsvSource(delimiter = '|',
             value = {
               "PLAIN|org.apache.kafka.common.security.plain.PlainLoginModule required username=\"user\" password=\"a; quoted value\";",
               "PLAIN|org.apache.kafka.common.security.plain.PlainLoginModule required;",
               "SCRAM-SHA-256|org.apache.kafka.common.security.scram.ScramLoginModule required username=\"user\" password=\"a; quoted value\";",
               "SCRAM-SHA-512|org.apache.kafka.common.security.scram.ScramLoginModule required username=\"user\" password=\"p\" tokenauth=\"true\";",
               "SCRAM-SHA-512|org.apache.kafka.common.security.plain.PlainLoginModule required username=\"user\" password=\"p\";",
               "OAUTHBEARER|org.apache.kafka.common.security.oauthbearer.OAuthBearerLoginModule required clientId=\"id\" clientSecret=\"a; quoted value\" scope=\"read\" extension_logicalCluster=\"lkc-1\";",
               "AWS_MSK_IAM|software.amazon.msk.auth.iam.IAMLoginModule required awsRoleArn=\"arn:aws:iam::111111111111:role/example\" awsRoleAccessKeyId=\"key-id\" awsRoleSecretAccessKey=\"a; quoted value\" awsAddDefaultProviders=\"false\";",
               "AWS_MSK_IAM|software.amazon.msk.auth.iam.IAMLoginModule required awsRoleArn=\"arn:aws:iam::111111111111:role/example\" awsRoleAccessKeyId=\"key-id\" awsRoleSecretAccessKey=\"secret\" awsRoleSessionToken=\"token\" awsRoleSessionName=\"airbyte\" awsRoleExternalId=\"id\" awsStsRegion=\"us-east-1\" awsShouldUseFips=\"true\" awsMaxRetries=\"5\" awsMaxBackOffTimeMs=\"1000\" awsAddDefaultProviders=\"false\";"
             })
  void cloudAllowsSupportedLoginModules(final String mechanism, final String jaas) throws Exception {
    final KafkaSource source = source("CLOUD");
    final JsonNode config = config("SASL_SSL");
    final ObjectNode protocol = (ObjectNode) config.get("protocol");
    protocol.put("sasl_mechanism", mechanism);
    protocol.put("oauthbearer_token_endpoint_url", "https://identity.example/token");
    protocol.put("sasl_jaas_config", jaas);
    final KafkaFormat format = mock(KafkaFormat.class);
    when(format.isAccessible()).thenReturn(true);
    when(format.getStreams()).thenReturn(List.of());
    try (final MockedStatic<KafkaFormatFactory> factory = mockStatic(KafkaFormatFactory.class)) {
      factory.when(() -> KafkaFormatFactory.getFormat(config)).thenReturn(format);
      assertEquals(Status.SUCCEEDED, source.check(config).getStatus());
      source.discover(config);
      source.read(config, new ConfiguredAirbyteCatalog().withStreams(List.of()), null);
      verify(format).read();
    }
  }

  @ParameterizedTest
  @CsvSource(delimiter = '|',
             value = {
               "GSSAPI|com.sun.security.auth.module.Krb5LoginModule required;",
               "PLAIN|com.sun.security.auth.module.Krb5LoginModule required useKeyTab=\"true\" keyTab=\"sensitive-test-value\";",
               "GSSAPI|org.apache.kafka.common.security.plain.PlainLoginModule required username=\"user\" password=\"sensitive-test-value\";",
               "UNKNOWN|org.apache.kafka.common.security.plain.PlainLoginModule required username=\"user\" password=\"sensitive-test-value\";",
               "plain|org.apache.kafka.common.security.plain.PlainLoginModule required username=\"user\" password=\"sensitive-test-value\";",
               "''|org.apache.kafka.common.security.plain.PlainLoginModule required username=\"user\" password=\"sensitive-test-value\";",
               "GSSAPI|com.sun.security.auth.module.Krb5LoginModule required useKeyTab=\"true\" keyTab=\"sensitive-test-value\" principal=\"user\";",
               "GSSAPI|com.sun.security.auth.module.Krb5LoginModule required useTicketCache=\"true\" ticketCache=\"sensitive-test-value\" debug=\"true\";",
               "PLAIN|org.apache.kafka.common.security.plain.PlainLoginModule required username=\"user\" password=\"p\" serviceName=\"sensitive-test-value\";",
               "SCRAM-SHA-256|org.apache.kafka.common.security.scram.ScramLoginModule required username=\"user\" password=\"p\" clientId=\"sensitive-test-value\";",
               "OAUTHBEARER|org.apache.kafka.common.security.oauthbearer.OAuthBearerLoginModule required clientId=\"id\" clientSecret=\"s\" ssl.truststore.location=\"sensitive-test-value\";",
               "OAUTHBEARER|org.apache.kafka.common.security.oauthbearer.OAuthBearerLoginModule required clientId=\"id\" clientSecret=\"s\" ssl.engine.factory.class=\"sensitive-test-value\";",
               "OAUTHBEARER|org.apache.kafka.common.security.oauthbearer.OAuthBearerLoginModule required clientId=\"id\" clientSecret=\"s\" unsecuredLoginStringClaim_sub=\"sensitive-test-value\";",
               "AWS_MSK_IAM|software.amazon.msk.auth.iam.IAMLoginModule required;",
               "AWS_MSK_IAM|software.amazon.msk.auth.iam.IAMLoginModule required awsDebugCreds=\"true\";",
               "AWS_MSK_IAM|software.amazon.msk.auth.iam.IAMLoginModule required awsProfileName=\"sensitive-test-value\";",
               "AWS_MSK_IAM|software.amazon.msk.auth.iam.IAMLoginModule required awsRoleArn=\"sensitive-test-value\";",
               "AWS_MSK_IAM|software.amazon.msk.auth.iam.IAMLoginModule required awsRoleArn=\"sensitive-test-value\" awsRoleExternalId=\"id\";",
               "AWS_MSK_IAM|software.amazon.msk.auth.iam.IAMLoginModule required awsRoleArn=\"sensitive-test-value\" awsRoleAccessKeyId=\"key-id\";",
               "AWS_MSK_IAM|software.amazon.msk.auth.iam.IAMLoginModule required awsRoleArn=\"sensitive-test-value\" awsRoleSecretAccessKey=\"secret\";",
               "AWS_MSK_IAM|software.amazon.msk.auth.iam.IAMLoginModule required awsRoleAccessKeyId=\"key-id\" awsRoleSecretAccessKey=\"sensitive-test-value\";",
               "AWS_MSK_IAM|software.amazon.msk.auth.iam.IAMLoginModule required awsRoleArn=\"\" awsRoleAccessKeyId=\"key-id\" awsRoleSecretAccessKey=\"sensitive-test-value\";",
               "AWS_MSK_IAM|software.amazon.msk.auth.iam.IAMLoginModule required awsRoleArn=\"arn\" awsRoleAccessKeyId=\" \" awsRoleSecretAccessKey=\"sensitive-test-value\";",
               "AWS_MSK_IAM|software.amazon.msk.auth.iam.IAMLoginModule required awsRoleArn=\"arn\" awsRoleAccessKeyId=\"key-id\" awsRoleSecretAccessKey=\"sensitive-test-value\" awsAddDefaultProviders=\"true\";",
               "AWS_MSK_IAM|software.amazon.msk.auth.iam.IAMLoginModule required awsRoleArn=\"arn\" awsRoleAccessKeyId=\"key-id\" awsRoleSecretAccessKey=\"sensitive-test-value\" awsAddDefaultProviders=\"FALSE\";",
               "AWS_MSK_IAM|software.amazon.msk.auth.iam.IAMLoginModule required awsRoleArn=\"arn\" awsRoleAccessKeyId=\"key-id\" awsRoleSecretAccessKey=\"sensitive-test-value\" awsProfileName=\"default\";",
               "AWS_MSK_IAM|software.amazon.msk.auth.iam.IAMLoginModule required awsRoleArn=\"arn\" awsRoleAccessKeyId=\"key-id\" awsRoleSecretAccessKey=\"sensitive-test-value\" awsDebugCreds=\"true\";",
               "AWS_MSK_IAM|software.amazon.msk.auth.iam.IAMLoginModule required awsRoleArn=\"arn\" awsRoleAccessKeyId=\"key-id\" awsRoleSecretAccessKey=\"sensitive-test-value\" awsMskRegionProvider=\"com.example.Provider\";",
               "AWS_MSK_IAM|software.amazon.msk.auth.iam.IAMLoginModule required awsRoleArn=\"arn\" awsRoleAccessKeyId=\"key-id\" awsRoleSecretAccessKey=\"sensitive-test-value\" awsStsRegion=\"us-east-1.example.com\";",
               "AWS_MSK_IAM|software.amazon.msk.auth.iam.IAMLoginModule required awsRoleArn=\"arn\" awsRoleAccessKeyId=\"key-id\" awsRoleSecretAccessKey=\"sensitive-test-value\" awsMaxRetries=\"many\";",
               "AWS_MSK_IAM|software.amazon.msk.auth.iam.IAMLoginModule required awsRoleArn=\"arn\" awsRoleAccessKeyId=\"key-id\" awsRoleSecretAccessKey=\"sensitive-test-value\"; // note; text",
               "AWS_MSK_IAM|org.apache.kafka.common.security.plain.PlainLoginModule required username=\"user\" password=\"sensitive-test-value\";",
               "AWS_MSK_IAM|org.apache.kafka.common.security.scram.ScramLoginModule required username=\"user\" password=\"sensitive-test-value\";",
               "PLAIN|software.amazon.msk.auth.iam.IAMLoginModule required awsRoleArn=\"arn\" awsRoleAccessKeyId=\"key-id\" awsRoleSecretAccessKey=\"sensitive-test-value\";",
               "aws_msk_iam|software.amazon.msk.auth.iam.IAMLoginModule required awsRoleArn=\"arn\" awsRoleAccessKeyId=\"key-id\" awsRoleSecretAccessKey=\"sensitive-test-value\";"
             })
  void cloudRejectsLoginModuleOptionsBeforeConnecting(final String mechanism, final String jaas) {
    final KafkaSource source = source("CLOUD");
    final JsonNode config = config("SASL_SSL");
    final ObjectNode protocol = (ObjectNode) config.get("protocol");
    protocol.put("sasl_mechanism", mechanism);
    protocol.put("sasl_jaas_config", jaas);
    try (final MockedStatic<KafkaFormatFactory> factory = mockStatic(KafkaFormatFactory.class)) {
      final ConfigErrorException error = assertThrows(ConfigErrorException.class, () -> source.check(config));
      assertFalse(error.getMessage().contains("sensitive-test-value"));
      assertThrows(ConfigErrorException.class, () -> source.discover(config));
      assertThrows(ConfigErrorException.class, () -> source.read(config, new ConfiguredAirbyteCatalog().withStreams(List.of()), null));
      factory.verifyNoInteractions();
    }
  }

  @ParameterizedTest
  @ValueSource(strings = {
    "software.amazon.msk.auth.iam.IAMLoginModule required awsRoleArn=\"arn:aws:iam::111111111111:role/example\" awsRoleAccessKeyId=\"key-id\" awsRoleSecretAccessKey=\"a; quoted value\";",
    "software.amazon.msk.auth.iam.IAMLoginModule required\n  awsRoleArn=\"arn:aws:iam::111111111111:role/example\"\n  awsRoleAccessKeyId=\"key-id\"\n  awsRoleSecretAccessKey=\"secret\"\n  awsStsRegion=\"eu-west-1\" ;  \n"
  })
  void cloudDisablesDefaultCredentialProvidersForIamLoginModule(final String jaas) throws Exception {
    final KafkaSource source = source("CLOUD");
    final JsonNode config = config("SASL_SSL");
    final ObjectNode protocol = (ObjectNode) config.get("protocol");
    protocol.put("sasl_mechanism", "AWS_MSK_IAM");
    protocol.put("sasl_jaas_config", jaas);
    final KafkaFormat format = mock(KafkaFormat.class);
    when(format.isAccessible()).thenReturn(true);
    when(format.getStreams()).thenReturn(List.of());
    try (final MockedStatic<KafkaFormatFactory> factory = mockStatic(KafkaFormatFactory.class)) {
      factory.when(() -> KafkaFormatFactory.getFormat(any())).thenReturn(format);
      assertEquals(Status.SUCCEEDED, source.check(config).getStatus());
      source.discover(config);
      source.read(config, new ConfiguredAirbyteCatalog().withStreams(List.of()), null);

      final ArgumentCaptor<JsonNode> connected = ArgumentCaptor.forClass(JsonNode.class);
      factory.verify(() -> KafkaFormatFactory.getFormat(connected.capture()), atLeastOnce());
      for (final JsonNode used : connected.getAllValues()) {
        final List<AppConfigurationEntry> entries = JaasContext
            .loadClientContext(Map.of(SaslConfigs.SASL_JAAS_CONFIG, new Password(used.get("protocol").get("sasl_jaas_config").asText())))
            .configurationEntries();
        assertEquals(1, entries.size());
        assertEquals("software.amazon.msk.auth.iam.IAMLoginModule", entries.get(0).getLoginModuleName());
        assertEquals("false", entries.get(0).getOptions().get("awsAddDefaultProviders"));
        assertEquals("key-id", entries.get(0).getOptions().get("awsRoleAccessKeyId"));
      }
    }
    assertEquals(jaas, protocol.get("sasl_jaas_config").asText());
  }

  private JsonNode avroConfig(final String schemaRegistryUrl) {
    final JsonNode config = config("SASL_SSL");
    final ObjectNode messageFormat = ((ObjectNode) config).putObject("MessageFormat");
    messageFormat.put("deserialization_type", "AVRO");
    messageFormat.put("deserialization_strategy", "TopicNameStrategy");
    if (schemaRegistryUrl != null) {
      messageFormat.put("schema_registry_url", schemaRegistryUrl);
    }
    return config;
  }

  @ParameterizedTest
  @NullAndEmptySource
  @ValueSource(strings = {
    "http://schema-registry.example",
    "mock://scope",
    "file:/tmp/schema",
    "not a URL",
    "https://user:sensitive-test-value@schema-registry.example",
    "https://schema-registry.example#fragment",
    "https://127.0.0.1",
    "https://localhost:8081",
    "https://0.0.0.0",
    "https://2130706433",
    "https://169.254.169.254/latest",
    "https://10.0.0.1",
    "https://172.16.0.1",
    "https://192.168.1.1",
    "https://100.64.0.1",
    "https://[::1]",
    "https://[fd00::1]",
    "https://[fe80::1]",
    "https://[::ffff:169.254.169.254]",
    "https://unknown.example",
    "https://private.example",
    "https://mixed.example",
    "https://no-address.example",
    "https://0.0.0.1",
    "https://198.18.0.1",
    "https://240.0.0.1",
    "https://255.255.255.255",
    "https://[64:ff9b::a9fe:a9fe]",
    "https://192.0.0.1",
    "https://192.0.2.1",
    "https://192.88.99.1",
    "https://198.51.100.1",
    "https://203.0.113.10",
    "https://[2001:db8::1]",
    "https://[2001:2::1]",
    "https://[100::1]",
    "https://schema-registry.example,https://unknown.example",
    "https://schema-registry.example,http://other.example",
    "https://schema-registry.example , https://10.0.0.1",
    "https://schema-registry.example,",
    " https://schema-registry.example"
  })
  void cloudRejectsUnsafeSchemaRegistryUrlsBeforeConnecting(final String schemaRegistryUrl) {
    final KafkaSource source = source("CLOUD");
    final JsonNode config = avroConfig(schemaRegistryUrl);
    try (final MockedStatic<KafkaFormatFactory> factory = mockStatic(KafkaFormatFactory.class)) {
      final ConfigErrorException error = assertThrows(ConfigErrorException.class, () -> source.check(config));
      assertFalse(error.getMessage().contains("sensitive-test-value"));
      assertThrows(ConfigErrorException.class, () -> source.discover(config));
      assertThrows(ConfigErrorException.class, () -> source.read(config, new ConfiguredAirbyteCatalog().withStreams(List.of()), null));
      factory.verifyNoInteractions();
    }
  }

  @ParameterizedTest
  @CsvSource(delimiter = '|',
             value = {
               "CLOUD|https://schema-registry.example",
               "CLOUD|https://schema-registry.example:8081/path?query=1",
               "CLOUD|HTTPS://8.8.8.8",
               "CLOUD|https://[2001:4860:4860::8888]",
               "CLOUD|https://192.0.1.1",
               "CLOUD|https://198.51.101.1",
               "CLOUD|https://[2001:db9::1]",
               "CLOUD|https://[2001:3::1]",
               "CLOUD|https://schema-registry.example , https://other.example",
               "CLOUD|https://schema-registry.example,https://other.example",
               "OSS|http://localhost:8081",
               "OSS|http://user:password@10.0.0.1",
               "OSS|mock://scope"
             })
  void schemaRegistryUrlsThatStayAccepted(final String deployment, final String schemaRegistryUrl) throws Exception {
    final KafkaSource source = source(deployment);
    final JsonNode config = avroConfig(schemaRegistryUrl);
    final KafkaFormat format = mock(KafkaFormat.class);
    when(format.isAccessible()).thenReturn(true);
    when(format.getStreams()).thenReturn(List.of());
    try (final MockedStatic<KafkaFormatFactory> factory = mockStatic(KafkaFormatFactory.class)) {
      factory.when(() -> KafkaFormatFactory.getFormat(config)).thenReturn(format);
      assertEquals(Status.SUCCEEDED, source.check(config).getStatus());
      source.discover(config);
      source.read(config, new ConfiguredAirbyteCatalog().withStreams(List.of()), null);
      verify(format).read();
    }
  }

  @Test
  void cloudDoesNotRequireASchemaRegistryForJson() {
    final KafkaSource source = source("CLOUD");
    final JsonNode config = config("SASL_SSL");
    ((ObjectNode) config).putObject("MessageFormat").put("deserialization_type", "JSON").put("schema_registry_url", "http://10.0.0.1");
    final KafkaFormat format = mock(KafkaFormat.class);
    when(format.isAccessible()).thenReturn(true);
    try (final MockedStatic<KafkaFormatFactory> factory = mockStatic(KafkaFormatFactory.class)) {
      factory.when(() -> KafkaFormatFactory.getFormat(config)).thenReturn(format);
      assertEquals(Status.SUCCEEDED, source.check(config).getStatus());
    }
  }

  @ParameterizedTest
  @ValueSource(strings = {"http://identity.example/token", "file:/tmp/token"})
  void nonCloudAllowsLegacyOAuthEndpoints(final String endpoint) throws Exception {
    final KafkaSource source = source("OSS");
    final JsonNode config = config("SASL_SSL");
    final ObjectNode protocol = (ObjectNode) config.get("protocol");
    protocol.put("sasl_mechanism", "OAUTHBEARER");
    protocol.put("oauthbearer_token_endpoint_url", endpoint);
    final KafkaFormat format = mock(KafkaFormat.class);
    when(format.isAccessible()).thenReturn(true);
    when(format.getStreams()).thenReturn(List.of());
    try (final MockedStatic<KafkaFormatFactory> factory = mockStatic(KafkaFormatFactory.class)) {
      factory.when(() -> KafkaFormatFactory.getFormat(config)).thenReturn(format);
      assertEquals(Status.SUCCEEDED, source.check(config).getStatus());
      source.discover(config);
      source.read(config, new ConfiguredAirbyteCatalog().withStreams(List.of()), null);
      verify(format).read();
    }
  }

}
