/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */

package io.airbyte.integrations.source.singlestore;

import io.airbyte.commons.exceptions.ConfigErrorException;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.regex.Pattern;

final class SingleStoreHost {

  static final String HOST_SYNTAX_MESSAGE = "Enter only the hostname in Host; put the port in the Port field.";
  private static final String LABEL = "[A-Za-z0-9_]([A-Za-z0-9_-]{0,61}[A-Za-z0-9_])?";
  private static final Pattern HOSTNAME = Pattern.compile(LABEL + "(\\." + LABEL + ")*");
  private static final Pattern IPV6_CHARACTERS = Pattern.compile("[0-9A-Fa-f:.]+");

  private SingleStoreHost() {}

  /**
   * Rejects a Host value that is not one hostname or IP address. The driver also reads connection
   * properties and host lists from the host part of its URL.
   */
  static void rejectUnsupportedHost(final String host) {
    if (host.length() <= 253 && HOSTNAME.matcher(host).matches()) {
      return;
    }
    String address = host.startsWith("[") && host.endsWith("]") ? host.substring(1, host.length() - 1) : host;
    if (address.contains(":") && IPV6_CHARACTERS.matcher(address).matches()) {
      try {
        // This character set permits only address literals, so no DNS lookup occurs.
        InetAddress.getByName(address);
        return;
      } catch (UnknownHostException e) {
        throw new ConfigErrorException(HOST_SYNTAX_MESSAGE);
      }
    }
    throw new ConfigErrorException(HOST_SYNTAX_MESSAGE);
  }

}
