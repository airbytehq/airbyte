/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */

package io.airbyte.integrations.source.tidb;

import com.mysql.cj.conf.ConnectionUrlParser;
import com.mysql.cj.conf.HostInfo;
import com.mysql.cj.conf.PropertyKey;
import io.airbyte.commons.exceptions.ConfigErrorException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.Set;

final class TiDBJdbcUrlParams {

  /**
   * Driver properties that the connector configuration does not accept, whether they come from JDBC
   * URL Params or from the Host or Database value in the URL: they make the driver read a file or a
   * URL on the machine that runs the connector, or load a class by name. The connector needs none of
   * them to read from TiDB.
   */
  private static final Set<PropertyKey> REJECTED_PROPERTIES = Set.of(
      // Files and URLs that the driver reads.
      PropertyKey.allowLoadLocalInfile,
      PropertyKey.allowLoadLocalInfileInPath,
      PropertyKey.allowUrlInLocalInfile,
      PropertyKey.clientCertificateKeyStoreUrl,
      PropertyKey.trustCertificateKeyStoreUrl,
      PropertyKey.ociConfigFile,
      PropertyKey.serverRSAPublicKeyFile,
      PropertyKey.xdevapiSslKeyStoreUrl,
      PropertyKey.xdevapiSslTrustStoreUrl,
      // A named set of driver properties, which the check cannot read.
      PropertyKey.useConfigs,
      // Named pipe connection: the driver opens the path as a local file.
      PropertyKey.PROTOCOL,
      PropertyKey.PATH,
      // Classes that the driver loads by name.
      PropertyKey.authenticationFidoCallbackHandler,
      PropertyKey.authenticationPlugins,
      PropertyKey.defaultAuthenticationPlugin,
      PropertyKey.clientInfoProvider,
      PropertyKey.connectionLifecycleInterceptors,
      PropertyKey.exceptionInterceptors,
      PropertyKey.ha_loadBalanceStrategy,
      PropertyKey.loadBalanceExceptionChecker,
      PropertyKey.loadBalanceSQLExceptionSubclassFailover,
      PropertyKey.logger,
      PropertyKey.profilerEventHandler,
      PropertyKey.propertiesTransform,
      PropertyKey.queryInfoCacheFactory,
      PropertyKey.queryInterceptors,
      PropertyKey.serverConfigCacheFactory,
      PropertyKey.socketFactory,
      PropertyKey.xdevapiCompressionExtensions);

  private TiDBJdbcUrlParams() {}

  /**
   * Rejects JDBC URL Params that name a driver property in {@link #REJECTED_PROPERTIES}. Every other
   * name is accepted, including a name that the driver does not know.
   * <ul>
   * <li>The name is read the way the driver reads it: the text before the first {@code =} of each
   * {@code &}-separated pair, URL-decoded and trimmed.</li>
   * <li>The name is resolved with the driver's own lookup, so the check follows the driver's rule for
   * letter case.</li>
   * </ul>
   */
  static void rejectRestrictedJdbcUrlParams(final String jdbcUrlParams) {
    if (jdbcUrlParams == null) {
      return;
    }
    for (final String pair : jdbcUrlParams.split("&")) {
      final int equals = pair.indexOf('=');
      final String name = decode(equals < 0 ? pair : pair.substring(0, equals)).trim();
      rejectRestrictedName(name);
    }
  }

  /**
   * Rejects a JDBC URL whose options, as the driver parses them, name a property in
   * {@link #REJECTED_PROPERTIES}. The Host and Database fields are written into the URL too, so this
   * check covers options that one of them adds to the URL.
   */
  static void rejectRestrictedUrlProperties(final String jdbcUrl) {
    // Only parse the URL: building a ConnectionUrl would already create the propertiesTransform class.
    final ConnectionUrlParser url = ConnectionUrlParser.parseConnectionString(jdbcUrl);
    for (final String name : url.getProperties().keySet()) {
      rejectRestrictedName(name.trim());
    }
    for (final HostInfo host : url.getHosts()) {
      for (final String name : host.getHostProperties().keySet()) {
        rejectRestrictedName(name.trim());
      }
    }
  }

  private static void rejectRestrictedName(final String name) {
    // fromValue returns null for a name that the driver does not know, and Set.of rejects null.
    final PropertyKey property = PropertyKey.fromValue(name);
    if (property != null && REJECTED_PROPERTIES.contains(property)) {
      throw new ConfigErrorException(
          "The connection settings add a JDBC parameter that is not supported. Remove it from JDBC URL Params, Host or Database.");
    }
  }

  /** Decodes like the driver: a name that is not valid URL encoding stays as written. */
  private static String decode(final String name) {
    try {
      return URLDecoder.decode(name, StandardCharsets.UTF_8);
    } catch (final IllegalArgumentException e) {
      return name;
    }
  }

}
