/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */

package io.airbyte.integrations.destination.singlestore;

import com.singlestore.jdbc.util.options.OptionAliases;
import io.airbyte.commons.exceptions.ConfigErrorException;
import java.util.Locale;
import java.util.Set;

final class SingleStoreJdbcUrlParams {

  /**
   * Driver properties that the JDBC URL Params field does not accept: they make the driver read a
   * file, a socket or an environment variable of the machine that runs the connector, or load a class
   * by name. {@code allowLocalInfile} stays accepted: the connector sets it to {@code true} itself to
   * load data, and its own value replaces the one in JDBC URL Params.
   */
  private static final Set<String> RESTRICTED_PROPERTIES = Set.of(
      "keystore", "truststore", "serversslcert", "pipe", "localsocket",
      "socketfactory", "tlssockettype", "credentialtype", "consolelogfilepath");

  private SingleStoreJdbcUrlParams() {}

  /**
   * Rejects JDBC URL Params that name a property in {@link #RESTRICTED_PROPERTIES}. Every other name is
   * accepted. The driver resolves aliases and matches property names without regard to letter case,
   * so the check does too.
   */
  static void rejectRestrictedJdbcUrlParams(final String jdbcUrlParams) {
    if (jdbcUrlParams == null) {
      return;
    }
    for (final String pair : jdbcUrlParams.split("&")) {
      final int equals = pair.indexOf('=');
      final String name = (equals < 0 ? pair : pair.substring(0, equals)).toLowerCase(Locale.ROOT);
      final String property = OptionAliases.OPTIONS_ALIASES.getOrDefault(name, name);
      if (RESTRICTED_PROPERTIES.contains(property.toLowerCase(Locale.ROOT))) {
        throw new ConfigErrorException("A parameter in JDBC URL Params is not supported. Remove it and try again.");
      }
    }
  }

}
