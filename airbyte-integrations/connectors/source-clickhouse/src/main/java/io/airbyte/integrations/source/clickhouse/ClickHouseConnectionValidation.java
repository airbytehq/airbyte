/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */

package io.airbyte.integrations.source.clickhouse;

import com.google.common.net.InetAddresses;
import io.airbyte.commons.exceptions.ConfigErrorException;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Checks the config values that become part of the ClickHouse JDBC URL.
 *
 * The error messages never contain text from the config, because a parameter value can be a
 * credential.
 */
final class ClickHouseConnectionValidation {

  static final String HOST_MESSAGE = "Host must be one hostname, IPv4 address, or IPv6 address in square brackets.";
  static final String DATABASE_MESSAGE = "Database Name cannot contain whitespace or the characters / ? # & % \\";
  static final String JDBC_URL_PARAMS_FORMAT_MESSAGE =
      "JDBC URL Params must be 'name=value' pairs separated by '&'. A value cannot contain whitespace or the characters ? # \\";
  static final String JDBC_URL_PARAMS_NAME_MESSAGE =
      "JDBC URL Params contains a parameter that this connector does not accept. The connector documentation lists the accepted parameters.";

  // A trailing dot marks an absolute DNS name.
  private static final Pattern HOSTNAME = Pattern.compile("[A-Za-z0-9]([A-Za-z0-9_.-]*[A-Za-z0-9])?\\.?");
  // No zone suffix: the address parser accepts any text after '%'.
  private static final Pattern IPV6_CHARACTERS = Pattern.compile("[0-9A-Fa-f:.]+");
  private static final Pattern DATABASE = Pattern.compile("[^\\s/?#&%\\\\]*");
  private static final Pattern PARAM_VALUE = Pattern.compile("[^\\s?#\\\\]+");

  // Only settings that tune the connection or a query. A setting that names a file, adds HTTP
  // headers or request parameters, loads a class, or changes the server, account or database is
  // not in the list.
  static final Set<String> ALLOWED_JDBC_URL_PARAMS = Set.of(
      "buffer_size",
      "compress",
      "compress_alogrithm",
      "compress_level",
      "connect_timeout",
      "connection_timeout",
      "decompress",
      "decompress_alogrithm",
      "decompress_level",
      "failover",
      "http_connection_provider",
      "http_keep_alive",
      "jdbc_ignore_unsupported_values",
      "loginTimeout",
      "max_block_size",
      "max_buffer_size",
      "max_bytes_before_external_group_by",
      "max_bytes_before_external_sort",
      "max_bytes_ratio_before_external_group_by",
      "max_bytes_ratio_before_external_sort",
      "max_execution_time",
      "max_memory_usage",
      "max_queued_buffers",
      "max_result_rows",
      "max_threads",
      "preferred_block_size_bytes",
      "read_buffer_size",
      "read_only",
      "retry",
      "session_timeout",
      "socket_keepalive",
      "socket_timeout",
      "ssl",
      "sslmode",
      "tls_config",
      "use_server_time_zone",
      "use_server_time_zone_for_dates",
      "use_time_zone",
      "write_buffer_size");

  private static final Set<String> ALLOWED_LOWERCASE =
      ALLOWED_JDBC_URL_PARAMS.stream().map(name -> name.toLowerCase(Locale.ROOT)).collect(Collectors.toUnmodifiableSet());

  private ClickHouseConnectionValidation() {}

  private static boolean isIpv6(final String address) {
    return address.contains(":") && IPV6_CHARACTERS.matcher(address).matches() && InetAddresses.isInetAddress(address);
  }

  static void host(final String host) {
    final boolean valid = host.startsWith("[") && host.endsWith("]") ? isIpv6(host.substring(1, host.length() - 1))
        : HOSTNAME.matcher(host).matches();
    if (!valid) {
      throw new ConfigErrorException(HOST_MESSAGE);
    }
  }

  static void database(final String database) {
    if (!DATABASE.matcher(database).matches()) {
      throw new ConfigErrorException(DATABASE_MESSAGE);
    }
  }

  /**
   * Rejects a pair that is not {@code name=value}, a value with a character that the URL gives
   * another meaning, and a name that is not in {@link #ALLOWED_JDBC_URL_PARAMS}. Names match without
   * regard to case.
   */
  static void jdbcUrlParams(final String jdbcUrlParams) {
    if (jdbcUrlParams == null || jdbcUrlParams.isEmpty()) {
      return;
    }
    for (final String pair : jdbcUrlParams.split("&")) {
      final String[] nameAndValue = pair.split("=", -1);
      if (nameAndValue.length != 2 || nameAndValue[0].isEmpty() || !PARAM_VALUE.matcher(nameAndValue[1]).matches()) {
        throw new ConfigErrorException(JDBC_URL_PARAMS_FORMAT_MESSAGE);
      }
      if (!ALLOWED_LOWERCASE.contains(nameAndValue[0].toLowerCase(Locale.ROOT))) {
        throw new ConfigErrorException(JDBC_URL_PARAMS_NAME_MESSAGE);
      }
    }
  }

}
