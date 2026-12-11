/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */

package io.airbyte.integrations.destination.mongodb;

import com.fasterxml.jackson.databind.JsonNode;
import io.airbyte.cdk.db.jdbc.JdbcUtils;
import io.airbyte.cdk.db.mongodb.MongoUtils;
import io.airbyte.commons.exceptions.ConfigErrorException;
import java.util.regex.Pattern;

/**
 * Checks the configuration values that the connector places in the MongoDB connection string.
 *
 * Each value must stay inside its own part of the connection string:
 * <ul>
 * <li>Host fields hold host names, ports and the separators of a host list.</li>
 * <li>The port holds digits.</li>
 * <li>The database name does not end the path part.</li>
 * <li>The replica set name does not start another option.</li>
 * <li>The username and password do not end the credentials part.</li>
 * </ul>
 */
final class MongodbConnectionValues {

  static final String INVALID_HOST_MESSAGE =
      "The host is not valid. Use host names or IP addresses, with letters, digits, '.', '-' and '_' only.";
  static final String INVALID_SERVER_ADDRESSES_MESSAGE =
      "The server addresses are not valid. Use a comma-separated list of host:port entries.";
  static final String INVALID_CLUSTER_URL_MESSAGE =
      "The cluster URL is not valid. Use the host name of the cluster, without a scheme, a path or options.";
  static final String INVALID_PORT_MESSAGE = "The port is not valid. Use digits only.";
  static final String INVALID_DATABASE_MESSAGE = "The database name is not valid. It must not contain '/', '?' or spaces.";
  static final String INVALID_REPLICA_SET_MESSAGE = "The replica set name is not valid. It must not contain '&' or ';'.";
  static final String INVALID_CREDENTIALS_MESSAGE =
      "The username and password must not contain '/'. Write it as %2F.";

  // The driver parses the host list, so this pattern only limits the characters: host names and
  // IPv4 addresses, ports, the commas and spaces of a list, and bracketed IPv6 addresses. A '%' is
  // accepted only as the start of the scope identifier of a bracketed IPv6 address.
  private static final Pattern HOSTS = Pattern.compile(
      "(?:\\[[\\p{XDigit}:.]+(?:%[\\p{L}\\p{N}._-]+)?]|[\\p{L}\\p{N}._:,\\s-])+");
  private static final Pattern PORT = Pattern.compile("\\d+");
  private static final Pattern DATABASE = Pattern.compile("[^/?\\s]*");
  // The driver separates connection options with '&' and with ';'.
  private static final Pattern REPLICA_SET = Pattern.compile("[^&;]*");
  // The driver decodes percent-encoded credentials, and it ends the credentials and host part at
  // the first '/'.
  private static final Pattern CREDENTIAL = Pattern.compile("[^/]*");

  private MongodbConnectionValues() {}

  /**
   * Rejects a configuration with a value that does not fit its part of the connection string.
   *
   * Only the values that the connection string uses are checked: the credentials of the
   * login/password authorization, and the fields of the selected instance type.
   *
   * @throws ConfigErrorException with a fixed message that does not contain the value
   */
  static void validate(final JsonNode config) {
    require(DATABASE, config.get(JdbcUtils.DATABASE_KEY), INVALID_DATABASE_MESSAGE);

    final JsonNode authentication = config.get(MongoUtils.AUTH_TYPE);
    if (authentication.get(MongoUtils.AUTHORIZATION).asText().equals(MongoUtils.LOGIN_AND_PASSWORD)) {
      require(CREDENTIAL, authentication.get(JdbcUtils.USERNAME_KEY), INVALID_CREDENTIALS_MESSAGE);
      require(CREDENTIAL, authentication.get(JdbcUtils.PASSWORD_KEY), INVALID_CREDENTIALS_MESSAGE);
    }

    // A configuration written for the first version of the specification has no instance type, and
    // has the host and port at the top level.
    if (!config.has(MongoUtils.INSTANCE_TYPE)) {
      validateHostAndPort(config);
      return;
    }
    final JsonNode instance = config.get(MongoUtils.INSTANCE_TYPE);
    switch (MongoUtils.MongoInstanceType.fromValue(instance.get(MongoUtils.INSTANCE).asText())) {
      case STANDALONE -> validateHostAndPort(instance);
      case REPLICA -> {
        require(HOSTS, instance.get(MongoUtils.SERVER_ADDRESSES), INVALID_SERVER_ADDRESSES_MESSAGE);
        require(REPLICA_SET, instance.get(MongoUtils.REPLICA_SET), INVALID_REPLICA_SET_MESSAGE);
      }
      case ATLAS -> require(HOSTS, instance.get(MongoUtils.CLUSTER_URL), INVALID_CLUSTER_URL_MESSAGE);
    }
  }

  private static void validateHostAndPort(final JsonNode hostAndPort) {
    require(HOSTS, hostAndPort.get(JdbcUtils.HOST_KEY), INVALID_HOST_MESSAGE);
    require(PORT, hostAndPort.get(JdbcUtils.PORT_KEY), INVALID_PORT_MESSAGE);
  }

  private static void require(final Pattern pattern, final JsonNode value, final String message) {
    if (value != null && !value.isNull() && !pattern.matcher(value.asText()).matches()) {
      throw new ConfigErrorException(message);
    }
  }

}
