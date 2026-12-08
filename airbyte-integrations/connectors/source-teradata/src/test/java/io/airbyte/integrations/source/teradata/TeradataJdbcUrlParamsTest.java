/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */

package io.airbyte.integrations.source.teradata;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.airbyte.cdk.db.jdbc.JdbcUtils;
import io.airbyte.commons.exceptions.ConfigErrorException;
import io.airbyte.commons.json.Jsons;
import io.airbyte.protocol.models.v0.AirbyteConnectionStatus;
import io.airbyte.protocol.models.v0.AirbyteConnectionStatus.Status;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class TeradataJdbcUrlParamsTest {

  private static final String MESSAGE = "A parameter in JDBC URL Params is not supported. Remove it and try again.";

  @ParameterizedTest
  @ValueSource(strings = {
    "BROWSER=/usr/bin/true",
    "browser=/usr/bin/true",
    "ELICIT_FILE_PATH=/tmp",
    "CODE_APPEND_FILE=/tmp/file",
    "LOGMECH=BROWSER",
    "logmech=browser",
    "TMODE=ANSI&ELICIT_FILE_PATH=/tmp",
    " BROWSER =/usr/bin/true",
    "LOGMECH=BROWSER=",
    "LOGMECH=BROWSER=="
  })
  void rejectsRestrictedParameter(final String jdbcUrlParams) {
    final ConfigErrorException error = assertThrows(ConfigErrorException.class,
        () -> TeradataJdbcUrlParams.rejectRestrictedJdbcUrlParams(JdbcUtils.parseJdbcParameters(jdbcUrlParams)));

    assertEquals(MESSAGE, error.getMessage());
  }

  @ParameterizedTest
  @ValueSource(strings = {
    "",
    "TMODE=ANSI",
    "LOGMECH=TD2",
    "LOGMECH=LDAP&TMODE=TERA",
    "BROWSER_TIMEOUT=60",
    "CHARSET=UTF8"
  })
  void acceptsOtherParameters(final String jdbcUrlParams) {
    assertDoesNotThrow(() -> TeradataJdbcUrlParams.rejectRestrictedJdbcUrlParams(JdbcUtils.parseJdbcParameters(jdbcUrlParams)));
  }

  @ParameterizedTest
  @ValueSource(strings = {
    "127.0.0.1/BROWSER=/usr/bin/true,X=",
    "td.example.com/LOGMECH=BROWSER",
    "td.example.com,BROWSER=/usr/bin/true",
    "td example.com",
    "[::1]/BROWSER=/usr/bin/true",
    ""
  })
  void rejectsHostThatIsNotAHostnameOrAddress(final String host) {
    final ConfigErrorException error = assertThrows(ConfigErrorException.class, () -> new TeradataSource().toDatabaseConfig(Jsons.jsonNode(Map.of(
        JdbcUtils.HOST_KEY, host,
        JdbcUtils.PORT_KEY, 1025,
        JdbcUtils.DATABASE_KEY, "db",
        JdbcUtils.USERNAME_KEY, "user"))));

    assertEquals("Enter only a hostname or an IP address in Host.", error.getMessage());
  }

  @ParameterizedTest
  @ValueSource(strings = {"td.example.com", "td-1.example.com", "td_host", "localhost", "10.0.0.5", "::1", "[2001:db8::1]"})
  void acceptsHostnameOrAddress(final String host) {
    final String jdbcUrl = new TeradataSource().toDatabaseConfig(Jsons.jsonNode(Map.of(
        JdbcUtils.HOST_KEY, host,
        JdbcUtils.PORT_KEY, 1025,
        JdbcUtils.DATABASE_KEY, "db",
        JdbcUtils.USERNAME_KEY, "user"))).get(JdbcUtils.JDBC_URL_KEY).asText();

    assertEquals("jdbc:teradata://" + host + "/DBS_PORT=1025", jdbcUrl);
  }

  @Test
  void checkFailsForRestrictedParameter() throws Exception {
    final AirbyteConnectionStatus status = new TeradataSource().check(Jsons.jsonNode(Map.of(
        JdbcUtils.HOST_KEY, "127.0.0.1",
        JdbcUtils.PORT_KEY, 1,
        JdbcUtils.DATABASE_KEY, "db",
        JdbcUtils.USERNAME_KEY, "user",
        JdbcUtils.JDBC_URL_PARAMS_KEY, "ELICIT_FILE_PATH=/tmp")));

    assertEquals(Status.FAILED, status.getStatus());
    assertTrue(status.getMessage().contains(MESSAGE), status.getMessage());
    assertFalse(status.getMessage().contains("/tmp"), status.getMessage());
  }

}
