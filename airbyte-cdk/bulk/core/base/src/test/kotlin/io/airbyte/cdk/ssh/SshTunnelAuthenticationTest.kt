/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.cdk.ssh

import io.airbyte.cdk.ConfigErrorException
import io.airbyte.cdk.ssh.SshTestFixture.DECOY_HOST_ALIAS
import io.airbyte.cdk.ssh.SshTestFixture.ECDSA
import io.airbyte.cdk.ssh.SshTestFixture.ED25519
import io.airbyte.cdk.ssh.SshTestFixture.PASSPHRASE
import io.airbyte.cdk.ssh.SshTestFixture.PASSWORD
import io.airbyte.cdk.ssh.SshTestFixture.PrivateKeys
import io.airbyte.cdk.ssh.SshTestFixture.RSA
import io.airbyte.cdk.ssh.SshTestFixture.Server
import io.airbyte.cdk.ssh.SshTestFixture.USER
import io.airbyte.cdk.ssh.SshTestFixture.key
import io.airbyte.cdk.ssh.SshTestFixture.keyMethod
import io.airbyte.cdk.ssh.SshTestFixture.open
import io.airbyte.cdk.ssh.SshTestFixture.passwordMethod
import io.airbyte.cdk.ssh.SshTestFixture.startServer
import io.airbyte.cdk.ssh.SshTestFixture.withTunnelSession
import java.net.ConnectException
import java.net.ServerSocket
import java.security.KeyPair
import java.security.PublicKey
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeoutException
import org.apache.sshd.client.SshClient
import org.apache.sshd.client.keyverifier.AcceptAllServerKeyVerifier
import org.apache.sshd.common.SshConstants
import org.apache.sshd.common.SshException
import org.apache.sshd.common.config.keys.KeyUtils
import org.apache.sshd.server.auth.keyboard.InteractiveChallenge
import org.apache.sshd.server.auth.keyboard.KeyboardInteractiveAuthenticator
import org.apache.sshd.server.session.ServerSession
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * How [openTunnelSession] logs in to the bastion: private keys with and without a passphrase, the
 * identities it does not use, and how failures are classified.
 */
class SshTunnelAuthenticationTest {
    private val hostKeys: List<KeyPair> = listOf(key("host"))
    private val userKey: KeyPair = key("user")

    @AfterEach
    fun cleanUp() {
        SshTestFixture.deleteDecoySshConfig()
    }

    private fun fingerprints(keys: Collection<PublicKey>): Set<String> =
        keys.map { KeyUtils.getFingerPrint(it) }.toSet()

    private fun configError(
        server: Server,
        method: SshTunnelMethodConfiguration,
        trust: SshTrustSettings = SshTrustSettings.NONE,
    ): ConfigErrorException =
        assertThrows(ConfigErrorException::class.java) { open(server, trust, method).close() }

    // ---- private keys ---------------------------------------------------------------------

    @Test
    fun `the passphrase of the tunnel method reaches the tunnel through the public entry point`() {
        val keyPair: KeyPair = key("user", ED25519)
        val content: String = PrivateKeys.openSsh(keyPair, PASSPHRASE)
        startServer(hostKeys).use { server ->
            server.acceptPassword = false
            server.acceptedUserKeys = listOf(keyPair.public)
            assertThrows(ConfigErrorException::class.java) {
                withTunnelSession(keyMethod(server, content)) {}
            }
            withTunnelSession(keyMethod(server, content).copy(sshKeyPassphrase = PASSPHRASE)) {
                assertTrue(it.address.port > 0)
            }
        }
    }

    @Test
    fun `a private key in every format logs in, with and without a passphrase`() {
        val files: List<Triple<String, KeyPair, (KeyPair, String?) -> String>> =
            listOf(
                Triple("OpenSSH", key("user", ED25519), PrivateKeys::openSsh),
                Triple("OpenSSH", key("user", ECDSA), PrivateKeys::openSsh),
                Triple("PEM", key("user", RSA), PrivateKeys::legacyPem),
                Triple("PEM", key("user", ECDSA), PrivateKeys::legacyPem),
                Triple("PKCS8", key("user", ED25519), PrivateKeys::pkcs8),
                Triple("PKCS8", key("user", RSA), PrivateKeys::pkcs8),
            )
        startServer(hostKeys).use { server ->
            server.acceptPassword = false
            for ((format, keyPair, write) in files) {
                server.acceptedUserKeys = listOf(keyPair.public)
                for (passphrase in listOf(null, PASSPHRASE)) {
                    server.offeredKeys.clear()
                    val content: String = write(keyPair, passphrase)
                    open(
                            server,
                            SshTrustSettings(sshKeyPassphrase = passphrase),
                            keyMethod(server, content),
                        )
                        .use { assertTrue(it.address.port > 0, format) }
                    // The configured key was offered, and nothing else.
                    assertEquals(
                        fingerprints(listOf(keyPair.public)),
                        fingerprints(server.offeredKeys),
                    )
                }
            }
        }
    }

    @Test
    fun `the single-line key with escaped line breaks logs in`() {
        startServer(hostKeys).use { server ->
            server.acceptedUserKeys = listOf(userKey.public)
            val escaped: String = PrivateKeys.openSsh(userKey, PASSPHRASE).replace("\n", "\\n")
            open(
                    server,
                    SshTrustSettings(sshKeyPassphrase = PASSPHRASE),
                    keyMethod(server, escaped),
                )
                .use { assertTrue(it.address.port > 0) }
        }
    }

    @Test
    fun `a key that cannot be read is a config error before anything is sent to the bastion`() {
        startServer(hostKeys).use { server ->
            server.acceptedUserKeys = listOf(userKey.public)
            val encrypted: String = PrivateKeys.pkcs8(userKey, PASSPHRASE)

            val missing = configError(server, keyMethod(server, encrypted))
            assertTrue(missing.message!!.contains("protected by a passphrase"), missing.message)

            val wrong =
                configError(
                    server,
                    keyMethod(server, encrypted),
                    SshTrustSettings(sshKeyPassphrase = "not-the-passphrase"),
                )
            assertTrue(wrong.message!!.contains("cannot be decrypted"), wrong.message)
            assertFalse(wrong.message!!.contains("not-the-passphrase"))

            val noKey = configError(server, keyMethod(server, "this is not a key"))
            assertTrue(noKey.message!!.contains("no private key was found"), noKey.message)

            assertEquals(0, server.sessions.get())
        }
    }

    // ---- refused logins -------------------------------------------------------------------

    @Test
    fun `a key that the bastion does not know is a config error`() {
        startServer(hostKeys).use { server ->
            server.acceptPassword = false
            server.acceptedUserKeys = listOf(key("another-user").public)
            val content: String = PrivateKeys.openSsh(userKey)
            val error = configError(server, keyMethod(server, content))
            assertEquals(
                "The SSH bastion refused the login of user '$USER' with the configured private " +
                    "key. Check the user name and the private key, and that the bastion allows " +
                    "this kind of authentication.",
                error.message,
            )
            val cause = assertInstanceOf(SshException::class.java, error.cause)
            assertEquals(
                SshConstants.SSH2_DISCONNECT_NO_MORE_AUTH_METHODS_AVAILABLE,
                cause.disconnectCode,
            )
        }
    }

    @Test
    fun `a wrong password is a config error that does not show the password`() {
        startServer(hostKeys).use { server ->
            val error = configError(server, passwordMethod(server, password = "a-wrong-password"))
            assertEquals(
                "The SSH bastion refused the login of user '$USER' with the configured " +
                    "password. Check the user name and the password, and that the bastion " +
                    "allows this kind of authentication.",
                error.message,
            )
            assertFalse(
                generateSequence<Throwable>(error) { it.cause }
                    .any {
                        it.message.orEmpty().contains("a-wrong-password")
                    },
            )
        }
    }

    @Test
    fun `the password logs in when keyboard-interactive asks for something else`() {
        // A bastion whose keyboard-interactive method does not ask for the password, or not in
        // words that the library takes for a password prompt (a one-time code, a prompt in
        // another language), and that takes the password method as well.
        for (prompt in listOf("Verification code: ", "Mot de passe : ")) {
            val answers = CopyOnWriteArrayList<List<String>>()
            startServer(hostKeys) {
                    keyboardInteractiveAuthenticator = asking(prompt, answers)
                }
                .use { server ->
                    open(server).close()
                    // Sent once, by the password method; keyboard-interactive answered nothing.
                    assertEquals(listOf(PASSWORD), server.passwordAttempts, prompt)
                    assertEquals(emptyList<List<String>>(), answers, prompt)

                    // A wrong password is sent once here, too.
                    server.passwordAttempts.clear()
                    configError(server, passwordMethod(server, password = "a-wrong-password"))
                    assertEquals(listOf("a-wrong-password"), server.passwordAttempts, prompt)
                    assertEquals(emptyList<List<String>>(), answers, prompt)
                }
        }
    }

    @Test
    fun `a password that keyboard-interactive sent is not sent again by the password method`() {
        startServer(hostKeys).use { server ->
            // The bastion asks "Password: " for keyboard-interactive and takes the password
            // method as well: a wrong password is sent once.
            configError(server, passwordMethod(server, password = "a-wrong-password"))
            assertEquals(listOf("a-wrong-password"), server.passwordAttempts)
            server.passwordAttempts.clear()
            open(server).close()
            assertEquals(listOf(PASSWORD), server.passwordAttempts)
        }
        // The methods are the library's, by name and order.
        assertEquals(
            SshClient.DEFAULT_USER_AUTH_FACTORIES.map { it.name },
            sshUserAuthFactories().map { it.name },
        )
        assertEquals(
            listOf("publickey", "keyboard-interactive", "password"),
            sshUserAuthFactories().map { it.name },
        )
    }

    @Test
    fun `the password is handed out until keyboard-interactive has sent it`() {
        val password = SshSessionPassword(PASSWORD)
        // Every authentication method gets it, once each.
        val first: Iterator<String> = password.loadPasswords(null).iterator()
        assertEquals(PASSWORD, first.next())
        assertFalse(first.hasNext())
        assertEquals(listOf(PASSWORD), password.loadPasswords(null).toList())
        // Not after keyboard-interactive answered a password prompt with it, whenever the other
        // method asked for its passwords.
        val asked: Iterable<String> = password.loadPasswords(null)
        password.sentByKeyboardInteractive()
        assertEquals(emptyList<String>(), asked.toList())
        assertEquals(emptyList<String>(), password.loadPasswords(null).toList())
        // The bastion took it and wants another method as well: that method gets it.
        password.acceptedByBastion()
        assertEquals(listOf(PASSWORD), password.loadPasswords(null).toList())
        assertFalse(password.toString().contains(PASSWORD))
    }

    /** A keyboard-interactive method that asks one hidden [prompt] and accepts no answer. */
    private fun asking(prompt: String, answers: MutableList<List<String>>) =
        object : KeyboardInteractiveAuthenticator {
            override fun generateChallenge(
                session: ServerSession?,
                username: String?,
                lang: String?,
                subMethods: String?,
            ): InteractiveChallenge =
                InteractiveChallenge().apply {
                    interactionName = "Second factor"
                    interactionInstruction = ""
                    languageTag = "en"
                    addPrompt(prompt, false)
                }

            override fun authenticate(
                session: ServerSession?,
                username: String?,
                responses: List<String>?,
            ): Boolean {
                answers.add(responses.orEmpty())
                return false
            }
        }

    @Test
    fun `a wrong user is a config error`() {
        startServer(hostKeys).use { server ->
            server.acceptedUserKeys = listOf(userKey.public)
            val withPassword = configError(server, passwordMethod(server, user = "somebody-else"))
            assertTrue(
                withPassword.message!!.contains("user 'somebody-else'"),
                withPassword.message,
            )
            val withKey =
                configError(
                    server,
                    keyMethod(server, PrivateKeys.openSsh(userKey), user = "somebody-else"),
                )
            assertTrue(withKey.message!!.contains("configured private key"), withKey.message)
            // The user name is trimmed, as before.
            open(server, method = passwordMethod(server, user = " $USER ")).close()
        }
    }

    @Test
    fun `an authentication method that the bastion does not allow is a config error`() {
        startServer(hostKeys) { passwordAuthenticator = null }
            .use { server ->
                val error = configError(server, passwordMethod(server))
                assertTrue(error.message!!.contains("refused the login"), error.message)
            }
    }

    // ---- failures that keep their classification ------------------------------------------

    private val verifier = SshHostKeyVerifier(SshTrustedHostMaterial.NONE, "localhost")

    @Test
    fun `a timeout is the same config error as before`() {
        val timeout =
            SshException(
                "DefaultConnectFuture[user@bastion/10.0.0.7:22]: Failed to get operation result " +
                    "within specified timeout: 15000 msec",
            )
        val mapped: RuntimeException = mapSshTunnelFailure(timeout, verifier, USER, "password")
        assertInstanceOf(ConfigErrorException::class.java, mapped)
        assertEquals(SSH_TIMEOUT_DISPLAY_MESSAGE, mapped.message)
        assertSame(timeout, mapped.cause)
        // What the library raises has a TimeoutException as its cause: that tells a timeout,
        // whatever the message says, and classifies it for a reconnect.
        val reworded = SshException("The operation took too long", TimeoutException("15000 msec"))
        val classified: SshTunnelAttemptFailure =
            classifySshTunnelFailure(reworded, verifier, USER, "password")
        assertEquals(SshTunnelFailureKind.TIMEOUT, classified.kind)
        assertEquals("the bastion did not answer in time", classified.reason)
        assertInstanceOf(ConfigErrorException::class.java, classified.failure)
        assertEquals(SSH_TIMEOUT_DISPLAY_MESSAGE, classified.failure.message)
        // Any other failure with the same words elsewhere is not a timeout.
        val other = SshException("Connection reset")
        assertEquals(
            SshTunnelFailureKind.NETWORK,
            classifySshTunnelFailure(other, verifier, USER, "password").kind,
        )
    }

    @Test
    fun `every certificate refusal of the library is a config error in words of our own`() {
        val prefix = "KeyExchange signature verification failed"
        val refusals: List<Pair<String, String>> =
            listOf(
                "$prefix, not a host key (2) USER for key ID=AAAA" to
                    "it is a user certificate, not a host certificate",
                "$prefix, CA expired for key ID=AAAA" to "it is expired or not valid yet",
                "Found invalid signature alg AAAA for key ID=AAAA using a ssh-rsa CA key" to
                    "its signature algorithm does not fit its CA key",
                "KeyExchange CA signature verification failed for key type=ssh-rsa of key ID=AAAA" to
                    "its CA signature does not verify",
                "$prefix, invalid principal bastion for key ID=AAAA - allowed=[AAAA]" to
                    "none of its principals matches the configured tunnel host",
                "$prefix, could not determine connect host for key ID=AAAA" to
                    "its principals could not be matched against the tunnel host",
                "$prefix because the certificate has no principals; key ID=AAAA" to
                    "it names no principal",
                "$prefix, unrecognized critical options [AAAA] for key ID=AAAA" to
                    "it has critical options, which are not supported",
            )
        for ((libraryMessage, reason) in refusals) {
            val failure =
                SshException(SshConstants.SSH2_DISCONNECT_KEY_EXCHANGE_FAILED, libraryMessage)
            val mapped: RuntimeException = mapSshTunnelFailure(failure, verifier, USER, "password")
            assertInstanceOf(ConfigErrorException::class.java, mapped, libraryMessage)
            assertTrue(
                mapped.message!!.startsWith(
                    "The SSH bastion presented a host certificate that was refused: $reason. ",
                ),
                mapped.message,
            )
            assertFalse(mapped.message!!.contains("AAAA"), mapped.message)
            assertSame(failure, mapped.cause)
            // The same text under another disconnect code is not a certificate refusal.
            assertEquals(
                RuntimeException::class.java,
                mapSshTunnelFailure(SshException(libraryMessage), verifier, USER, "password")
                    .javaClass,
            )
        }
    }

    @Test
    fun `any other failure is wrapped in a RuntimeException as before`() {
        for (failure in
            listOf(
                SshException("Session is being closed"),
                SshException(SshConstants.SSH2_DISCONNECT_PROTOCOL_ERROR, "Protocol error"),
                // A failed key exchange that is not about a host certificate.
                SshException(
                    SshConstants.SSH2_DISCONNECT_KEY_EXCHANGE_FAILED,
                    "Unable to negotiate key exchange for kex algorithms",
                ),
                SshException(
                    SshConstants.SSH2_DISCONNECT_KEY_EXCHANGE_FAILED,
                    "KeyExchange signature verification failed for key type=ssh-ed25519",
                ),
            )) {
            val mapped: RuntimeException = mapSshTunnelFailure(failure, verifier, USER, "password")
            assertEquals(RuntimeException::class.java, mapped.javaClass)
            assertSame(failure, mapped.cause)
        }
    }

    @Test
    fun `a refused connection is not a config error`() {
        val closedPort: Int = ServerSocket(0).use { it.localPort }
        val error =
            assertThrows(RuntimeException::class.java) {
                openTunnelSession(
                        SshTestFixture.remote,
                        SshPasswordAuthTunnelMethod("localhost", closedPort, USER, PASSWORD),
                        SshTestFixture.options,
                        SshTrustSettings.NONE,
                    )
                    .close()
            }
        assertEquals(RuntimeException::class.java, error.javaClass)
        val sshException = assertInstanceOf(SshException::class.java, error.cause)
        assertInstanceOf(ConnectException::class.java, sshException.cause)
    }

    // ---- identities and configuration of the user home ------------------------------------

    /** Logs in with the library's default client and a wrong password; true when it got in. */
    private fun defaultLibraryClientLogsIn(host: String, port: Int): Boolean {
        val client: SshClient = SshClient.setUpDefaultClient()
        client.serverKeyVerifier = AcceptAllServerKeyVerifier.INSTANCE
        try {
            client.start()
            client.connect(USER, host, port).verify(SshTestFixture.timeout).session.use { session ->
                session.addPasswordIdentity("a-wrong-password")
                session.auth().verify(SshTestFixture.timeout)
                return session.isAuthenticated
            }
        } finally {
            client.stop()
        }
    }

    @Test
    fun `control - a default library client uses the identity and the ssh config of the user home`() {
        // Shows that the decoy home is in effect, so that the tests below prove something.
        startServer(hostKeys).use { server ->
            server.acceptPassword = false
            // The library's default client logs in with ~/.ssh/id_ed25519 ...
            server.acceptedUserKeys = listOf(SshTestFixture.decoyIdentity.public)
            assertTrue(defaultLibraryClientLogsIn("localhost", server.port))
            // ... and with the key that only ~/.ssh/config names, on a host that only
            // ~/.ssh/config knows.
            server.acceptedUserKeys = listOf(SshTestFixture.decoyConfigIdentity.public)
            SshTestFixture.writeDecoySshConfig(server.port)
            assertTrue(defaultLibraryClientLogsIn(DECOY_HOST_ALIAS, server.port))
        }
    }

    @Test
    fun `key authentication offers the configured key and no identity of the user home`() {
        startServer(hostKeys).use { server ->
            // The bastion knows the identities of the user home, and not the configured key.
            server.acceptPassword = false
            server.acceptedUserKeys =
                listOf(
                    SshTestFixture.decoyIdentity.public,
                    SshTestFixture.decoyConfigIdentity.public,
                )
            SshTestFixture.writeDecoySshConfig(server.port)
            val error = configError(server, keyMethod(server, PrivateKeys.openSsh(userKey)))
            assertTrue(error.message!!.contains("refused the login"), error.message)
            assertEquals(fingerprints(listOf(userKey.public)), fingerprints(server.offeredKeys))
        }
    }

    @Test
    fun `password authentication offers no key at all`() {
        startServer(hostKeys).use { server ->
            server.acceptedUserKeys =
                listOf(
                    SshTestFixture.decoyIdentity.public,
                    SshTestFixture.decoyConfigIdentity.public,
                )
            SshTestFixture.writeDecoySshConfig(server.port)
            val error = configError(server, passwordMethod(server, password = "a-wrong-password"))
            assertTrue(error.message!!.contains("refused the login"), error.message)
            assertTrue(server.offeredKeys.isEmpty())
            // And with the right password, still none.
            open(server).close()
            assertTrue(server.offeredKeys.isEmpty())
        }
    }

    @Test
    fun `the ssh config of the user home does not redirect the connection`() {
        startServer(hostKeys).use { server ->
            server.acceptedUserKeys = listOf(SshTestFixture.decoyConfigIdentity.public)
            SshTestFixture.writeDecoySshConfig(server.port)
            // Only ~/.ssh/config could take a connection to this name to the test server. How the
            // attempt fails is up to the resolver of the machine; that it never reaches the
            // server is what counts.
            for (method in
                listOf(
                    passwordMethod(server, host = DECOY_HOST_ALIAS),
                    keyMethod(server, PrivateKeys.openSsh(userKey), host = DECOY_HOST_ALIAS),
                )) {
                assertThrows(Exception::class.java) { open(server, method = method).close() }
            }
            assertEquals(0, server.sessions.get())
        }
    }
}
