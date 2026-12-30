/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */

package io.airbyte.integrations.destination.mysql

import io.airbyte.commons.exceptions.ConfigErrorException
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.assertDoesNotThrow
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

class MySQLHostTest {
    @ParameterizedTest
    @ValueSource(
        strings =
            [
                "localhost",
                "db",
                "db.example.com",
                "my-db_1.internal",
                "10.0.0.1",
                "::1",
                "[::1]",
                "2001:db8::1",
                "[2001:db8::ff00:42:8329]",
                "::ffff:10.0.0.1",
            ],
    )
    fun testAcceptsOneHostnameOrIpAddress(host: String) {
        assertDoesNotThrow { rejectUnsupportedHost(host) }
    }

    @ParameterizedTest
    @ValueSource(
        strings =
            [
                "",
                " ",
                "host1,host2",
                "host1:3306,host2",
                "host:3306",
                "(host=db,port=3306)",
                "address=(host=db)(port=3306)",
                "db(key=value)",
                "db/database",
                "db?key=value",
                "db&key=value",
                "db;key=value",
                "user@db",
                "user:password@db",
                "db name",
                " db",
                "db ",
                "db\tname",
                "db%2Cother",
                "db%20",
                "-db",
                "db-",
                "db..example.com",
                ".db",
                "db.",
                "[db]",
                "[::1",
                "::1]",
                "[::1]:3306",
                "::1%eth0",
                "[::1%25eth0]",
                ":::",
                "1:2:3:4:5:6:7:8:9",
                "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa.example.com",
            ],
    )
    fun testRejectsEveryOtherHostValue(host: String) {
        val e = assertThrows<ConfigErrorException> { rejectUnsupportedHost(host) }
        assertEquals("Enter only the hostname in Host; put the port in the Port field.", e.message)
    }

    @ParameterizedTest
    @ValueSource(strings = ["1", "3306", "65535"])
    fun testAcceptsPortNumber(port: String) {
        assertDoesNotThrow { rejectUnsupportedPort(port) }
    }

    @ParameterizedTest
    @ValueSource(
        strings =
            ["", "3306/db", "3306?key=value", "3306,db2:3307", " 3306", "-1", "123456", "port"],
    )
    fun testRejectsEveryOtherPortValue(port: String) {
        val e = assertThrows<ConfigErrorException> { rejectUnsupportedPort(port) }
        assertEquals("Port must be a number.", e.message)
    }
}
