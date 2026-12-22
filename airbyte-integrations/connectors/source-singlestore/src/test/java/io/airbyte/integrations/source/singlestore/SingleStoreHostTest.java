/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */

package io.airbyte.integrations.source.singlestore;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import io.airbyte.commons.exceptions.ConfigErrorException;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class SingleStoreHostTest {

  @ParameterizedTest
  @ValueSource(strings = {"localhost", "db", "db.example.com", "my-db_1.internal", "10.0.0.1", "::1", "[::1]",
    "2001:db8::1", "[2001:db8::ff00:42:8329]", "::ffff:10.0.0.1"})
  void acceptsOneHostnameOrIpAddress(String host) {
    assertDoesNotThrow(() -> SingleStoreHost.rejectUnsupportedHost(host));
  }

  @ParameterizedTest
  @ValueSource(strings = {"", " ", "host1,host2", "host1:3306,host2", "host:3306", "(host=db,port=3306)",
    "address=(host=db)(port=3306)", "db(key=value)", "db/database", "db?key=value", "db&key=value", "db;key=value",
    "user@db", "user:password@db", "db name", " db", "db ", "db\tname", "db%2Cother", "db%20", "-db", "db-",
    "db..example.com", ".db", "db.", "[db]", "[::1", "::1]", "[::1]:3306", "::1%eth0", "[::1%25eth0]", ":::",
    "1:2:3:4:5:6:7:8:9", "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa.example.com"})
  void rejectsOtherHostSyntax(String host) {
    ConfigErrorException error = assertThrows(ConfigErrorException.class, () -> SingleStoreHost.rejectUnsupportedHost(host));
    assertEquals(SingleStoreHost.HOST_SYNTAX_MESSAGE, error.getMessage());
    assertNull(error.getCause());
  }

}
