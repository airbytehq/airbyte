/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */

package io.airbyte.integrations.source.postgres

import io.airbyte.cdk.ConfigErrorException
import io.airbyte.integrations.source.postgres.config.PostgresSourceConfigurationFactory
import io.airbyte.integrations.source.postgres.config.PostgresSourceConfigurationSpecification
import io.airbyte.integrations.source.postgres.config.SslVerifyCertificate
import io.airbyte.integrations.source.postgres.config.StandardReplicationMethodConfigurationSpecification
import java.sql.Connection
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.api.assertThrows
import org.testcontainers.containers.PostgreSQLContainer

/**
 * The CDC replication connection is opened separately from the regular JDBC connections. It must
 * use the same driver properties, including SSL, except for the settings replication requires.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class PostgresSourceReplicationSslTest {

    private val container: PostgreSQLContainer<*> =
        PostgreSQLContainer("postgres:17-bullseye").withCommand("postgres -c wal_level=logical")

    @BeforeAll
    fun startContainer() {
        container.start()
        exec(
            """
            set -e
            mkdir -p /certs && cd /certs
            openssl req -new -x509 -days 2 -nodes -newkey rsa:2048 -keyout ca.key -out ca.crt -subj /CN=test-ca
            openssl req -new -x509 -days 2 -nodes -newkey rsa:2048 -keyout other-ca.key -out other-ca.crt -subj /CN=other-ca
            openssl req -new -nodes -newkey rsa:2048 -keyout server.key -out server.csr -subj /CN=localhost
            openssl x509 -req -in server.csr -CA ca.crt -CAkey ca.key -CAcreateserial -out server.crt -days 2
            openssl genrsa -out client.key 2048
            openssl req -new -key client.key -out client.csr -subj /CN=${container.username}
            openssl x509 -req -in client.csr -CA ca.crt -CAkey ca.key -CAcreateserial -out client.crt -days 2
            chown postgres /certs/* && chmod 600 /certs/server.key
            cat > "${'$'}PGDATA/pg_hba.conf" <<EOF
            local all all trust
            hostnossl all all all reject
            hostssl all all all scram-sha-256 clientcert=verify-full
            hostssl replication all all scram-sha-256 clientcert=verify-full
            EOF
            for setting in "ssl_cert_file='/certs/server.crt'" "ssl_key_file='/certs/server.key'" \
                "ssl_ca_file='/certs/ca.crt'" "ssl=on"; do
              psql -U ${container.username} -d ${container.databaseName} -c "ALTER SYSTEM SET ${'$'}setting"
            done
            psql -U ${container.username} -d ${container.databaseName} -c "SELECT pg_reload_conf()"
            for i in ${'$'}(seq 1 50); do
              [ "${'$'}(psql -U ${container.username} -d ${container.databaseName} -Atc 'SHOW ssl')" = on ] && exit 0
              sleep 0.1
            done
            exit 1
            """
                .trimIndent()
                .lines()
                .joinToString("\n") { it.trim() },
        )
    }

    @AfterAll
    fun stopContainer() {
        container.stop()
    }

    private fun exec(script: String): String {
        val result = container.execInContainer("bash", "-c", script)
        check(result.exitCode == 0) { "Container command failed: ${result.stderr}" }
        return result.stdout
    }

    private fun factory(
        caFile: String,
        jdbcUrlParams: String = "",
    ): PostgresSourceJdbcConnectionFactory {
        val spec =
            PostgresSourceConfigurationSpecification().apply {
                host = container.host
                port = container.getMappedPort(PostgreSQLContainer.POSTGRESQL_PORT)
                username = container.username
                password = container.password
                this.jdbcUrlParams = jdbcUrlParams
                encryptionJson =
                    SslVerifyCertificate().apply {
                        sslCertificate = exec("cat /certs/$caFile")
                        sslClientCertificate = exec("cat /certs/client.crt")
                        sslClientKey = exec("cat /certs/client.key")
                    }
                database = container.databaseName
                schemas = listOf("public")
                checkpointTargetIntervalSeconds = 60
                maxDbConnections = 1
                setIncrementalConfigurationSpecificationValue(
                    StandardReplicationMethodConfigurationSpecification,
                )
            }
        return PostgresSourceJdbcConnectionFactory(
            PostgresSourceConfigurationFactory(featureFlags = emptySet()).make(spec),
        )
    }

    @Test
    fun replicationConnectionUsesClientCertificate() {
        val factory = factory("ca.crt")
        assertEquals("verify-ca", factory.replicationProps["sslmode"])

        (factory.getReplication() as Connection).use { connection ->
            connection.createStatement().use { statement ->
                statement
                    .executeQuery(
                        "SELECT a.backend_type, s.ssl, s.client_dn " +
                            "FROM pg_stat_ssl s JOIN pg_stat_activity a USING (pid) " +
                            "WHERE pid = pg_backend_pid()",
                    )
                    .use { rs ->
                        assertTrue(rs.next())
                        assertEquals("walsender", rs.getString(1))
                        assertTrue(rs.getBoolean(2))
                        assertEquals("/CN=${container.username}", rs.getString(3))
                    }
            }
        }
    }

    @Test
    fun replicationConnectionKeepsUserPropertiesButForcesReplicationSettings() {
        val factory =
            factory(
                "ca.crt",
                "options=-c%20statement_timeout%3D4321&socketTimeout=30" +
                    "&preferQueryMode=extended&ApplicationName=custom&assumeMinServerVersion=9.0",
            )
        assertEquals("30", factory.replicationProps["socketTimeout"])
        assertEquals("simple", factory.replicationProps["preferQueryMode"])
        assertEquals("9.4", factory.replicationProps["assumeMinServerVersion"])

        (factory.getReplication() as Connection).use { connection ->
            connection.createStatement().use { statement ->
                statement
                    .executeQuery(
                        "SELECT backend_type, application_name, " +
                            "current_setting('statement_timeout') " +
                            "FROM pg_stat_activity WHERE pid = pg_backend_pid()",
                    )
                    .use { rs ->
                        assertTrue(rs.next())
                        assertEquals("walsender", rs.getString(1))
                        assertEquals("Airbyte CDC Streaming", rs.getString(2))
                        assertEquals("4321ms", rs.getString(3))
                    }
            }
        }
    }

    @Test
    fun replicationConnectionVerifiesServerCertificate() {
        val exception =
            assertThrows<ConfigErrorException> { factory("other-ca.crt").getReplication() }
        assertTrue(
            exception.cause?.message?.contains("PKIX path building failed") == true,
            "Expected a server certificate verification failure, got: ${exception.cause}",
        )
    }
}
