/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */

package io.airbyte.integrations.source.oracle;

import com.google.common.net.InetAddresses;
import io.airbyte.commons.exceptions.ConfigErrorException;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Checks the config values that become part of the Oracle connect descriptor or of the driver
 * properties.
 *
 * The error messages never contain text from the config, because a parameter value can be a
 * credential.
 */
final class OracleConnectionValidation {

  static final String HOST_MESSAGE = "Host must be one hostname, IPv4 address, or IPv6 address.";
  static final String SID_MESSAGE = "SID can contain only letters, digits, and the characters _ . $ # -";
  static final String SERVICE_NAME_MESSAGE = "Service Name can contain only letters, digits, and the characters _ . $ # -";
  static final String JDBC_URL_PARAMS_FORMAT_MESSAGE = "JDBC URL Params must be 'name=value' pairs separated by '&'.";
  static final String JDBC_URL_PARAMS_NAME_MESSAGE =
      "JDBC URL Params contains a parameter that this connector does not accept. The connector documentation lists the accepted parameters.";

  // A trailing dot marks an absolute DNS name.
  private static final Pattern HOSTNAME = Pattern.compile("[A-Za-z0-9]([A-Za-z0-9_.-]*[A-Za-z0-9])?\\.?");
  // No zone suffix: the address parser accepts any text after '%'.
  private static final Pattern IPV6_CHARACTERS = Pattern.compile("[0-9A-Fa-f:.]+");
  private static final Pattern DESCRIPTOR_NAME = Pattern.compile("[A-Za-z0-9_.$#-]+");

  // Only settings that tune the session or the transport. A setting that names a file, a store, a
  // wallet, a directory, an authentication service or another account is not in the list.
  static final Set<String> ALLOWED_JDBC_URL_PARAMS = Set.of(
      "RETRY_COUNT",
      "RETRY_DELAY",
      "defaultBatchValue",
      "defaultRowPrefetch",
      "defaultNChar",
      "fixedString",
      "includeSynonyms",
      "processEscapes",
      "remarksReporting",
      "restrictGetTables",
      "ssl_server_dn_match",
      "useFetchSizeWithLongColumn",
      "oracle.jdbc.J2EE13Compliant",
      "oracle.jdbc.ReadTimeout",
      "oracle.jdbc.StreamChunkSize",
      "oracle.jdbc.TcpNoDelay",
      "oracle.jdbc.convertNcharLiterals",
      "oracle.jdbc.defaultLobPrefetchSize",
      "oracle.jdbc.defaultNChar",
      "oracle.jdbc.fanEnabled",
      "oracle.jdbc.implicitStatementCacheSize",
      "oracle.jdbc.mapDateToTimestamp",
      "oracle.jdbc.maxCachedBufferSize",
      "oracle.jdbc.timestampTzInGmt",
      "oracle.jdbc.timezoneAsRegion",
      "oracle.jdbc.use1900AsYearForTime",
      "oracle.jdbc.useFetchSizeWithLongColumn",
      "oracle.jdbc.useThreadLocalBufferCache",
      "oracle.net.CONNECT_TIMEOUT",
      "oracle.net.DOWN_HOSTS_TIMEOUT",
      "oracle.net.OUTBOUND_CONNECT_TIMEOUT",
      "oracle.net.READ_TIMEOUT",
      "oracle.net.crypto_checksum_client",
      "oracle.net.crypto_checksum_types_client",
      "oracle.net.disableOob",
      "oracle.net.encryption_client",
      "oracle.net.encryption_types_client",
      "oracle.net.keepAlive",
      "oracle.net.networkCompression",
      "oracle.net.networkCompressionLevels",
      "oracle.net.networkCompressionThreshold",
      "oracle.net.ssl_cipher_suites",
      "oracle.net.ssl_server_cert_dn",
      "oracle.net.ssl_server_dn_match",
      "oracle.net.ssl_version",
      "v$session.machine",
      "v$session.osuser",
      "v$session.process",
      "v$session.program",
      "v$session.terminal");

  private static final Set<String> ALLOWED_LOWERCASE =
      ALLOWED_JDBC_URL_PARAMS.stream().map(name -> name.toLowerCase(Locale.ROOT)).collect(Collectors.toUnmodifiableSet());

  private OracleConnectionValidation() {}

  private static boolean isIpv6(final String address) {
    return address.contains(":") && IPV6_CHARACTERS.matcher(address).matches() && InetAddresses.isInetAddress(address);
  }

  static void host(final String host) {
    final boolean valid = host.contains(":") ? isIpv6(host.startsWith("[") && host.endsWith("]") ? host.substring(1, host.length() - 1) : host)
        : HOSTNAME.matcher(host).matches();
    if (!valid) {
      throw new ConfigErrorException(HOST_MESSAGE);
    }
  }

  static void sid(final String sid) {
    if (!DESCRIPTOR_NAME.matcher(sid).matches()) {
      throw new ConfigErrorException(SID_MESSAGE);
    }
  }

  static void serviceName(final String serviceName) {
    if (!DESCRIPTOR_NAME.matcher(serviceName).matches()) {
      throw new ConfigErrorException(SERVICE_NAME_MESSAGE);
    }
  }

  /**
   * Rejects a pair that is not {@code name=value} and a name that is not in
   * {@link #ALLOWED_JDBC_URL_PARAMS}. Names match without regard to case.
   */
  static void jdbcUrlParams(final String jdbcUrlParams) {
    if (jdbcUrlParams == null || jdbcUrlParams.isBlank()) {
      return;
    }
    for (final String pair : jdbcUrlParams.split("&")) {
      final String[] nameAndValue = pair.split("=", -1);
      if (nameAndValue.length != 2 || nameAndValue[0].isEmpty() || nameAndValue[1].isEmpty()) {
        throw new ConfigErrorException(JDBC_URL_PARAMS_FORMAT_MESSAGE);
      }
      if (!ALLOWED_LOWERCASE.contains(nameAndValue[0].toLowerCase(Locale.ROOT))) {
        throw new ConfigErrorException(JDBC_URL_PARAMS_NAME_MESSAGE);
      }
    }
  }

}
