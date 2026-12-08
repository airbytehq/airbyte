/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */

package io.airbyte.integrations.source.kafka;

import io.airbyte.commons.exceptions.ConfigErrorException;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import javax.security.auth.login.AppConfigurationEntry;
import org.apache.kafka.common.config.SaslConfigs;
import org.apache.kafka.common.config.types.Password;
import org.apache.kafka.common.security.JaasContext;

/**
 * Validates the connection settings that Airbyte Cloud accepts.
 */
final class CloudSecurity {

  static final String JAAS_ERROR = "Airbyte Cloud requires one supported Kafka SASL JAAS login module. "
      + "Set SASL JAAS Config to use PlainLoginModule, ScramLoginModule, OAuthBearerLoginModule, or IAMLoginModule.";
  static final String JAAS_OPTIONS_ERROR = "Airbyte Cloud does not support one or more options in SASL JAAS Config. "
      + "See the Kafka source documentation for the options that each login module accepts.";
  static final String IAM_ERROR = "Airbyte Cloud requires IAMLoginModule to be used with the AWS_MSK_IAM SASL mechanism "
      + "and to set awsRoleArn, awsRoleAccessKeyId and awsRoleSecretAccessKey.";
  static final String SCHEMA_REGISTRY_ERROR = "Airbyte Cloud requires a public HTTPS Schema Registry. "
      + "Set schema_registry_url to valid HTTPS URLs without credentials or a fragment.";

  private static final String IAM_MECHANISM = "AWS_MSK_IAM";
  private static final String IAM_LOGIN_MODULE = "software.amazon.msk.auth.iam.IAMLoginModule";
  private static final Set<String> IAM_REQUIRED_OPTIONS = Set.of("awsRoleArn", "awsRoleAccessKeyId", "awsRoleSecretAccessKey");
  private static final String IAM_STS_REGION = "awsStsRegion";
  private static final Pattern AWS_REGION = Pattern.compile("[a-z0-9-]{1,32}");
  private static final Set<String> IAM_NUMBER_OPTIONS = Set.of("awsMaxRetries", "awsMaxBackOffTimeMs");
  private static final Pattern SMALL_NUMBER = Pattern.compile("[0-9]{1,6}");
  private static final String IAM_DEFAULT_PROVIDERS = "awsAddDefaultProviders";

  private record AllowedOptions(Set<String> names, String prefix) {

    boolean contains(final String option) {
      return names.contains(option) || (prefix != null && option.startsWith(prefix));
    }

  }

  private static final Map<String, AllowedOptions> LOGIN_MODULES = Map.of(
      "org.apache.kafka.common.security.plain.PlainLoginModule",
      new AllowedOptions(Set.of("username", "password"), null),
      "org.apache.kafka.common.security.scram.ScramLoginModule",
      new AllowedOptions(Set.of("username", "password", "tokenauth"), null),
      "org.apache.kafka.common.security.oauthbearer.OAuthBearerLoginModule",
      new AllowedOptions(Set.of("clientId", "clientSecret", "scope"), "extension_"),
      IAM_LOGIN_MODULE,
      new AllowedOptions(Set.of("awsRoleArn", "awsRoleAccessKeyId", "awsRoleSecretAccessKey", "awsRoleSessionToken", "awsRoleSessionName",
          "awsRoleExternalId", "awsShouldUseFips", "awsMaxRetries", "awsMaxBackOffTimeMs", IAM_STS_REGION, IAM_DEFAULT_PROVIDERS), null));

  private CloudSecurity() {}

  /**
   * Returns the JAAS config to give to the Kafka client, or rejects it with a config error.
   *
   * <ul>
   * <li>The config has exactly one login module, and it is in the allow list.</li>
   * <li>Every option of the module is in the allow list of that module.</li>
   * <li>IAMLoginModule and the AWS_MSK_IAM mechanism are only accepted together, because the
   * mechanism resolves AWS credentials from the process environment when it finds no IAMLoginModule
   * entry.</li>
   * <li>IAMLoginModule must name a role and the access keys that assume it. Without them the module
   * resolves AWS credentials from the process environment.</li>
   * <li>IAMLoginModule gets awsAddDefaultProviders="false", so a role that cannot be assumed fails
   * instead of resolving AWS credentials from the process environment.</li>
   * </ul>
   */
  static String saslJaasConfig(final String mechanism, final String jaasConfig) {
    final AppConfigurationEntry entry = singleEntry(jaasConfig);
    final AllowedOptions allowedOptions = LOGIN_MODULES.get(entry.getLoginModuleName());
    if (allowedOptions == null) {
      throw new ConfigErrorException(JAAS_ERROR);
    }
    final boolean isIamLoginModule = IAM_LOGIN_MODULE.equals(entry.getLoginModuleName());
    if (isIamLoginModule != IAM_MECHANISM.equals(mechanism)) {
      throw new ConfigErrorException(IAM_ERROR);
    }
    final Map<String, ?> options = entry.getOptions();
    if (!options.keySet().stream().allMatch(allowedOptions::contains)) {
      throw new ConfigErrorException(JAAS_OPTIONS_ERROR);
    }
    return isIamLoginModule ? iamJaasConfig(jaasConfig, options) : jaasConfig;
  }

  private static String iamJaasConfig(final String jaasConfig, final Map<String, ?> options) {
    if (!IAM_REQUIRED_OPTIONS.stream().allMatch(option -> isNotBlank(options.get(option)))) {
      throw new ConfigErrorException(IAM_ERROR);
    }
    if (options.containsKey(IAM_STS_REGION) && !AWS_REGION.matcher(String.valueOf(options.get(IAM_STS_REGION))).matches()) {
      throw new ConfigErrorException(JAAS_OPTIONS_ERROR);
    }
    if (!IAM_NUMBER_OPTIONS.stream().filter(options::containsKey)
        .allMatch(option -> SMALL_NUMBER.matcher(String.valueOf(options.get(option))).matches())) {
      throw new ConfigErrorException(JAAS_OPTIONS_ERROR);
    }
    if (options.containsKey(IAM_DEFAULT_PROVIDERS)) {
      if (!"false".equals(options.get(IAM_DEFAULT_PROVIDERS))) {
        throw new ConfigErrorException(JAAS_OPTIONS_ERROR);
      }
      return jaasConfig;
    }
    final String withoutDefaultProviders =
        jaasConfig.substring(0, jaasConfig.lastIndexOf(';')) + " " + IAM_DEFAULT_PROVIDERS + "=\"false\";";
    final Map<String, Object> expectedOptions = new HashMap<>(options);
    expectedOptions.put(IAM_DEFAULT_PROVIDERS, "false");
    final AppConfigurationEntry entry = singleEntry(withoutDefaultProviders);
    if (!IAM_LOGIN_MODULE.equals(entry.getLoginModuleName()) || !expectedOptions.equals(entry.getOptions())) {
      throw new ConfigErrorException(JAAS_ERROR);
    }
    return withoutDefaultProviders;
  }

  private static AppConfigurationEntry singleEntry(final String jaasConfig) {
    final List<AppConfigurationEntry> entries;
    try {
      entries = JaasContext.loadClientContext(Map.of(SaslConfigs.SASL_JAAS_CONFIG, new Password(jaasConfig))).configurationEntries();
    } catch (final IllegalArgumentException e) {
      throw new ConfigErrorException(JAAS_ERROR);
    }
    if (entries.size() != 1) {
      throw new ConfigErrorException(JAAS_ERROR);
    }
    return entries.get(0);
  }

  private static boolean isNotBlank(final Object value) {
    return value instanceof String && !((String) value).isBlank();
  }

  /**
   * Rejects a Schema Registry setting unless every URL in the comma-separated list is an HTTPS URL of
   * a public host.
   */
  static void validateSchemaRegistryUrls(final String urls) {
    // The same separator as the Schema Registry client, so each URL the client contacts is checked.
    for (final String url : urls.split("\\s*,\\s*", -1)) {
      if (!isHttpsUrl(url) || !isPublicHost(URI.create(url).getHost())) {
        throw new ConfigErrorException(SCHEMA_REGISTRY_ERROR);
      }
    }
  }

  static boolean isHttpsUrl(final String value) {
    try {
      final URI url = URI.create(value);
      return "https".equalsIgnoreCase(url.getScheme()) && url.getHost() != null
          && url.getRawUserInfo() == null && url.getRawFragment() == null;
    } catch (final IllegalArgumentException e) {
      return false;
    }
  }

  private static boolean isPublicHost(final String host) {
    final InetAddress[] addresses;
    try {
      addresses = InetAddress.getAllByName(host);
    } catch (final UnknownHostException e) {
      // A name that does not resolve cannot be contacted, so the client reports the failure.
      return true;
    }
    for (final InetAddress address : addresses) {
      if (address.isAnyLocalAddress() || address.isLoopbackAddress() || address.isLinkLocalAddress()
          || address.isSiteLocalAddress() || address.isMulticastAddress() || isSharedOrUniqueLocal(address)) {
        return false;
      }
    }
    return true;
  }

  private static boolean isSharedOrUniqueLocal(final InetAddress address) {
    final byte[] bytes = address.getAddress();
    if (address instanceof Inet6Address) {
      // fc00::/7
      return (bytes[0] & 0xfe) == 0xfc;
    }
    // 100.64.0.0/10
    return (bytes[0] & 0xff) == 100 && (bytes[1] & 0xc0) == 64;
  }

}
