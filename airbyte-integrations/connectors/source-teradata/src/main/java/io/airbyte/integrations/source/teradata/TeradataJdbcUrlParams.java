/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */

package io.airbyte.integrations.source.teradata;

import io.airbyte.commons.exceptions.ConfigErrorException;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

final class TeradataJdbcUrlParams {

  /**
   * Driver parameters that the JDBC URL Params field does not accept:
   * <ul>
   * <li>{@code BROWSER} is a command that the driver starts on the machine that runs the
   * connector.</li>
   * <li>{@code ELICIT_FILE_PATH} is a directory of that machine from which the driver sends the files
   * that the database asks for.</li>
   * <li>{@code CODE_APPEND_FILE} is a file of that machine to which the driver writes.</li>
   * </ul>
   */
  private static final Set<String> REJECTED_PARAMETERS = Set.of("BROWSER", "ELICIT_FILE_PATH", "CODE_APPEND_FILE");

  private static final String LOGON_MECHANISM_PARAMETER = "LOGMECH";

  /** With this logon mechanism the driver starts a browser command, also without {@code BROWSER}. */
  private static final String BROWSER_LOGON_MECHANISM = "BROWSER";

  private TeradataJdbcUrlParams() {}

  /**
   * Rejects the restricted JDBC URL Params, as parsed into the connection properties that the driver
   * receives. Every other name and value is accepted.
   * <ul>
   * <li>A name in {@link #REJECTED_PARAMETERS} is rejected.</li>
   * <li>{@code LOGMECH=BROWSER} is rejected. Other values of {@code LOGMECH} are accepted.</li>
   * </ul>
   * The driver matches parameter names and the logon mechanism without regard to letter case, so the
   * check does too.
   */
  static void rejectRestrictedJdbcUrlParams(final Map<String, String> connectionProperties) {
    for (final Map.Entry<String, String> property : connectionProperties.entrySet()) {
      final String name = property.getKey().trim();
      final String value = property.getValue() == null ? "" : property.getValue().trim();
      final boolean isBrowserLogon = name.equalsIgnoreCase(LOGON_MECHANISM_PARAMETER) && value.equalsIgnoreCase(BROWSER_LOGON_MECHANISM);
      if (REJECTED_PARAMETERS.contains(name.toUpperCase(Locale.ROOT)) || isBrowserLogon) {
        throw new ConfigErrorException("A parameter in JDBC URL Params is not supported. Remove it and try again.");
      }
    }
  }

}
