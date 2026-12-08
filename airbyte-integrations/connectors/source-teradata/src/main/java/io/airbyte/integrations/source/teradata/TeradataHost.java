/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */

package io.airbyte.integrations.source.teradata;

import io.airbyte.commons.exceptions.ConfigErrorException;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.regex.Pattern;

final class TeradataHost {

  private static final String HOSTNAME_LABEL = "[A-Za-z0-9_]([A-Za-z0-9_-]{0,61}[A-Za-z0-9_])?";
  private static final int HOSTNAME_MAX_LENGTH = 253;
  private static final Pattern HOSTNAME = Pattern.compile(HOSTNAME_LABEL + "(\\." + HOSTNAME_LABEL + ")*");
  private static final Pattern IPV6_ADDRESS_CHARACTERS = Pattern.compile("[0-9A-Fa-f:.]+");

  private TeradataHost() {}

  /**
   * Rejects a Host value that is not one hostname or one IP address.
   * <p>
   * The driver reads connection parameters from the text that follows the host in the JDBC URL. The
   * Host field accepts only:
   * <ul>
   * <li>a hostname: labels of letters, digits, hyphens and underscores, separated by dots</li>
   * <li>an IPv4 address</li>
   * <li>an IPv6 address, with or without square brackets</li>
   * </ul>
   */
  static void rejectUnsupportedHost(final String host) {
    if (host.length() <= HOSTNAME_MAX_LENGTH && HOSTNAME.matcher(host).matches()) {
      return;
    }
    final String unbracketed = host.startsWith("[") && host.endsWith("]") ? host.substring(1, host.length() - 1) : host;
    if (isIpv6Address(unbracketed)) {
      return;
    }
    throw new ConfigErrorException("Enter only a hostname or an IP address in Host.");
  }

  private static boolean isIpv6Address(final String text) {
    // With these characters only, getByName parses an address literal and does no name lookup.
    if (!text.contains(":") || !IPV6_ADDRESS_CHARACTERS.matcher(text).matches()) {
      return false;
    }
    try {
      InetAddress.getByName(text);
      return true;
    } catch (final UnknownHostException e) {
      return false;
    }
  }

}
