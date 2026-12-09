/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */

package io.airbyte.integrations.source.singlestore;

import com.singlestore.jdbc.util.options.OptionAliases;
import io.airbyte.commons.exceptions.ConfigErrorException;
import java.util.Locale;
import java.util.Set;

final class SingleStoreJdbcUrlParams {

  private static final Set<String> RESTRICTED_PROPERTIES = Set.of(
      "keystore", "truststore", "serversslcert", "allowlocalinfile", "pipe", "localsocket",
      "socketfactory", "tlssockettype", "credentialtype", "consolelogfilepath");

  private SingleStoreJdbcUrlParams() {}

  /**
   * Rejects parameters that access local resources or select driver providers. The driver resolves
   * aliases and matches property names without regard to letter case.
   */
  static void rejectRestrictedJdbcUrlParams(final String parameters) {
    if (parameters == null) {
      return;
    }
    for (String parameter : parameters.split("&")) {
      int equals = parameter.indexOf('=');
      String name = equals < 0 ? parameter : parameter.substring(0, equals);
      String lowerName = name.toLowerCase(Locale.ROOT);
      String property = OptionAliases.OPTIONS_ALIASES.getOrDefault(lowerName, name);
      if (RESTRICTED_PROPERTIES.contains(property.toLowerCase(Locale.ROOT))) {
        throw new ConfigErrorException("The JDBC parameter '" + name + "' is not supported. Remove it from the connection configuration.");
      }
    }
  }

}
