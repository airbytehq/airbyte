/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */

package io.airbyte.integrations.source.redshift;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.airbyte.cdk.db.jdbc.JdbcUtils;
import io.airbyte.commons.exceptions.ConfigErrorException;
import io.airbyte.commons.features.EnvVariableFeatureFlags;
import io.airbyte.commons.features.FeatureFlagsWrapper;
import io.airbyte.commons.json.Jsons;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class RedshiftConnectionConfigTest {

  private static final RedshiftSource CLOUD =
      new RedshiftSource(FeatureFlagsWrapper.overridingDeploymentMode(new EnvVariableFeatureFlags(), "CLOUD"));

  @Test
  void cloudRejectsAuthenticationOptionsEvenWhenBlank() {
    for (final String params : List.of("IAMAuth=true", " Plugin_Name = ", "connectTimeout=60&Profile=default")) {
      assertThrows(ConfigErrorException.class, () -> CLOUD.toDatabaseConfig(config("database", params)));
    }
  }

  @Test
  void cloudRejectsEmbeddedJdbcOptions() {
    for (final String delimiter : List.of(";", "?")) {
      assertThrows(ConfigErrorException.class, () -> CLOUD.toDatabaseConfig(config("database" + delimiter, "")),
          "database delimiter: " + delimiter);
      final ObjectNode config = (ObjectNode) config("database", "");
      config.put("host", "redshift.example.com" + delimiter);
      assertThrows(ConfigErrorException.class, () -> CLOUD.toDatabaseConfig(config), "host delimiter: " + delimiter);
    }
  }

  @Test
  void cloudRejectsAuthenticationOptionsInConnectionProperties() {
    final ObjectNode config = (ObjectNode) config("database", "");
    config.put(JdbcUtils.CONNECTION_PROPERTIES_KEY, "Plugin_Name= ");
    assertThrows(ConfigErrorException.class, () -> CLOUD.toDatabaseConfig(config));
  }

  @Test
  void cloudAcceptsOrdinaryAndBlankOptions() {
    assertTrue(connectionProperties(CLOUD, "connectTimeout=60").contains("connectTimeout=60"));
    assertFalse(connectionProperties(CLOUD, " ").endsWith("& "));
  }

  @Test
  void selfManagedPreservesAuthenticationOptions() {
    final RedshiftSource source =
        new RedshiftSource(FeatureFlagsWrapper.overridingDeploymentMode(new EnvVariableFeatureFlags(), "OSS"));
    assertTrue(connectionProperties(source, "Profile=default").contains("Profile=default"));
  }

  private static String connectionProperties(final RedshiftSource source, final String params) {
    return source.toDatabaseConfig(config("database", params)).get(JdbcUtils.CONNECTION_PROPERTIES_KEY).asText();
  }

  private static JsonNode config(final String database, final String params) {
    return Jsons.jsonNode(Map.of(
        "host", "redshift.example.com",
        "port", 5439,
        "database", database,
        "username", "user",
        "password", "password",
        "jdbc_url_params", params));
  }

}
