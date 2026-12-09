/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */

package io.airbyte.integrations.source.redshift;

import com.fasterxml.jackson.databind.JsonNode;
import com.google.common.collect.ImmutableMap;
import io.airbyte.cdk.db.factory.DatabaseDriver;
import io.airbyte.cdk.db.jdbc.JdbcDatabase;
import io.airbyte.cdk.db.jdbc.JdbcUtils;
import io.airbyte.cdk.db.jdbc.streaming.AdaptiveStreamingQueryConfig;
import io.airbyte.cdk.integrations.base.IntegrationRunner;
import io.airbyte.cdk.integrations.base.Source;
import io.airbyte.cdk.integrations.source.jdbc.AbstractJdbcSource;
import io.airbyte.cdk.integrations.source.jdbc.dto.JdbcPrivilegeDto;
import io.airbyte.cdk.integrations.source.relationaldb.TableInfo;
import io.airbyte.commons.exceptions.ConfigErrorException;
import io.airbyte.commons.features.EnvVariableFeatureFlags;
import io.airbyte.commons.features.FeatureFlags;
import io.airbyte.commons.json.Jsons;
import io.airbyte.protocol.models.CommonField;
import java.sql.JDBCType;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class RedshiftSource extends AbstractJdbcSource<JDBCType> {

  private static final Logger LOGGER = LoggerFactory.getLogger(RedshiftSource.class);
  private static final int INTERMEDIATE_STATE_EMISSION_FREQUENCY = 10_000;
  private static final Set<String> AUTHENTICATION_PROPERTIES = Set.of(
      "iam", "iamauth", "plugin_name", "credentials_provider", "profile", "accesskeyid", "secretaccesskey",
      "sessiontoken", "authprofile", "idp_host", "idp_port", "idp_tenant", "idp_response_timeout",
      "preferred_role", "login_url", "rolearn", "rolesessionname", "endpointurl", "stsendpointurl",
      "inifile", "inisection", "webidentitytoken", "partner_spid", "logintorp");

  public static final String DRIVER_CLASS = DatabaseDriver.REDSHIFT.getDriverClassName();
  private final FeatureFlags featureFlags;
  private List<String> schemas;

  // todo (cgardens) - clean up passing the dialect as null versus explicitly adding the case to the
  // constructor.
  public RedshiftSource() {
    this(new EnvVariableFeatureFlags());
  }

  RedshiftSource(final FeatureFlags featureFlags) {
    super(DRIVER_CLASS, AdaptiveStreamingQueryConfig::new, new RedshiftSourceOperations());
    this.featureFlags = featureFlags;
  }

  @Override
  public JsonNode toDatabaseConfig(final JsonNode redshiftConfig) {
    final String jdbcUrlParams = redshiftConfig.path(JdbcUtils.JDBC_URL_PARAMS_KEY).asText("");
    if ("CLOUD".equalsIgnoreCase(featureFlags.deploymentMode())) {
      validateCloudConnection(redshiftConfig);
      rejectAuthenticationProperties(jdbcUrlParams);
      rejectAuthenticationProperties(redshiftConfig.path(JdbcUtils.CONNECTION_PROPERTIES_KEY).asText(""));
    }
    final List<String> additionalProperties = new ArrayList<>();
    final ImmutableMap.Builder<Object, Object> builder = ImmutableMap.builder()
        .put(JdbcUtils.USERNAME_KEY, redshiftConfig.get(JdbcUtils.USERNAME_KEY).asText())
        .put(JdbcUtils.PASSWORD_KEY, redshiftConfig.get(JdbcUtils.PASSWORD_KEY).asText())
        .put(JdbcUtils.JDBC_URL_KEY, getJdbcUrl(redshiftConfig));

    if (redshiftConfig.has(JdbcUtils.SCHEMAS_KEY) && redshiftConfig.get(JdbcUtils.SCHEMAS_KEY).isArray()) {
      schemas = new ArrayList<>();
      for (final JsonNode schema : redshiftConfig.get(JdbcUtils.SCHEMAS_KEY)) {
        schemas.add(schema.asText());
      }

      if (schemas != null && !schemas.isEmpty()) {
        additionalProperties.add("currentSchema=" + String.join(",", schemas));
      }
    }

    addSsl(additionalProperties);

    if (!jdbcUrlParams.isBlank()) {
      additionalProperties.addAll(List.of(jdbcUrlParams.split("&")));
    }

    builder.put(JdbcUtils.CONNECTION_PROPERTIES_KEY, String.join("&", additionalProperties));

    return Jsons.jsonNode(builder
        .build());
  }

  private static void validateCloudConnection(final JsonNode config) {
    for (final String field : List.of(JdbcUtils.HOST_KEY, JdbcUtils.DATABASE_KEY)) {
      final String value = config.path(field).asText();
      if (value.indexOf('?') >= 0 || value.indexOf(';') >= 0) {
        throw new ConfigErrorException(
            "Enter only a Redshift hostname and database name. Put supported options in JDBC URL Parameters.");
      }
    }
  }

  private static void rejectAuthenticationProperties(final String params) {
    for (final String param : params.split("&")) {
      final String name = param.split("=", 2)[0].strip().toLowerCase(Locale.ROOT);
      if (AUTHENTICATION_PROPERTIES.contains(name)) {
        throw new ConfigErrorException(
            "Redshift JDBC authentication parameters are not supported on Airbyte Cloud. Remove them and use the configured database username and password.");
      }
    }
  }

  public static String getJdbcUrl(final JsonNode redshiftConfig) {
    return String.format(DatabaseDriver.REDSHIFT.getUrlFormatString(),
        redshiftConfig.get(JdbcUtils.HOST_KEY).asText(),
        redshiftConfig.get(JdbcUtils.PORT_KEY).asInt(),
        redshiftConfig.get(JdbcUtils.DATABASE_KEY).asText());
  }

  private void addSsl(final List<String> additionalProperties) {
    additionalProperties.add("ssl=true");
    additionalProperties.add("sslfactory=com.amazon.redshift.ssl.NonValidatingFactory");
  }

  @Override
  public List<TableInfo<CommonField<JDBCType>>> discoverInternal(final JdbcDatabase database) throws Exception {
    if (schemas != null && !schemas.isEmpty()) {
      // process explicitly selected (from UI) schemas
      final List<TableInfo<CommonField<JDBCType>>> internals = new ArrayList<>();
      for (final String schema : schemas) {
        LOGGER.debug("Discovering schema: {}", schema);
        internals.addAll(super.discoverInternal(database, schema));
      }
      for (final TableInfo<CommonField<JDBCType>> info : internals) {
        LOGGER.debug("Found table (schema: {}): {}", info.getNameSpace(), info.getName());
      }
      return internals;
    } else {
      LOGGER.info("No schemas explicitly set on UI to process, so will process all of existing schemas in DB");
      return super.discoverInternal(database);
    }
  }

  @Override
  public Set<String> getExcludedInternalNameSpaces() {
    return Set.of("information_schema", "pg_catalog", "pg_internal", "catalog_history");
  }

  @Override
  @SuppressWarnings("unchecked")
  public Set<JdbcPrivilegeDto> getPrivilegesTableForCurrentUser(final JdbcDatabase database, final String schema) throws SQLException {
    return new HashSet<>(database.bufferedResultSetQuery(
        connection -> {
          connection.setAutoCommit(true);
          final PreparedStatement ps = connection.prepareStatement(
              "SELECT schemaname, tablename "
                  + "FROM   pg_tables "
                  + "WHERE  has_table_privilege(schemaname||'.'||tablename, 'select') = true AND schemaname = ?;");
          ps.setString(1, schema);
          return ps.executeQuery();
        },
        resultSet -> {
          final JsonNode json = sourceOperations.rowToJson(resultSet);
          return JdbcPrivilegeDto.builder()
              .schemaName(json.get("schemaname").asText())
              .tableName(json.get("tablename").asText())
              .build();
        }));
  }

  @Override
  protected int getStateEmissionFrequency() {
    return INTERMEDIATE_STATE_EMISSION_FREQUENCY;
  }

  public static void main(final String[] args) throws Exception {
    final Source source = new RedshiftSource();
    LOGGER.info("starting source: {}", RedshiftSource.class);
    new IntegrationRunner(source).run(args);
    LOGGER.info("completed source: {}", RedshiftSource.class);
  }

}
