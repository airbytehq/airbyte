/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.cdk.ssh

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.StringWriter
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import java.security.KeyFactory
import java.security.KeyPair
import java.security.PrivateKey
import java.security.PublicKey
import java.security.interfaces.ECPrivateKey
import java.security.spec.PKCS8EncodedKeySpec
import java.time.Duration
import java.time.Instant
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import org.apache.logging.log4j.Level
import org.apache.logging.log4j.LogManager
import org.apache.logging.log4j.core.LogEvent
import org.apache.logging.log4j.core.LoggerContext
import org.apache.logging.log4j.core.appender.AbstractAppender
import org.apache.logging.log4j.core.config.Property
import org.apache.sshd.certificate.OpenSshCertificateBuilder
import org.apache.sshd.client.config.hosts.DefaultConfigFileHostEntryResolver
import org.apache.sshd.client.config.hosts.HostConfigEntry
import org.apache.sshd.common.config.keys.KeyUtils
import org.apache.sshd.common.config.keys.OpenSshCertificate
import org.apache.sshd.common.config.keys.PublicKeyEntry
import org.apache.sshd.common.config.keys.writer.openssh.OpenSSHKeyEncryptionContext
import org.apache.sshd.common.config.keys.writer.openssh.OpenSSHKeyPairResourceWriter
import org.apache.sshd.common.kex.KexProposalOption
import org.apache.sshd.common.keyprovider.HostKeyCertificateProvider
import org.apache.sshd.common.keyprovider.KeyPairProvider
import org.apache.sshd.common.session.Session
import org.apache.sshd.common.session.SessionListener
import org.apache.sshd.common.util.net.SshdSocketAddress
import org.apache.sshd.server.SshServer
import org.apache.sshd.server.forward.AcceptAllForwardingFilter
import org.bouncycastle.asn1.ASN1ObjectIdentifier
import org.bouncycastle.asn1.DERBitString
import org.bouncycastle.asn1.pkcs.PrivateKeyInfo
import org.bouncycastle.asn1.x509.AlgorithmIdentifier
import org.bouncycastle.asn1.x9.ECNamedCurveTable
import org.bouncycastle.asn1.x9.X962Parameters
import org.bouncycastle.asn1.x9.X9ObjectIdentifiers
import org.bouncycastle.jce.provider.BouncyCastleProvider
import org.bouncycastle.openssl.PKCS8Generator
import org.bouncycastle.openssl.jcajce.JcaPEMWriter
import org.bouncycastle.openssl.jcajce.JcaPKCS8Generator
import org.bouncycastle.openssl.jcajce.JceOpenSSLPKCS8EncryptorBuilder
import org.bouncycastle.openssl.jcajce.JcePEMEncryptorBuilder
import org.bouncycastle.util.io.pem.PemObject

/**
 * Shared set-up of the SSH tunnel tests: an in-process `SshServer` standing in for the bastion, and
 * keys, host certificates and private key files made in the JVM. No test here needs `ssh-keygen`,
 * `openssl`, an SSH server binary or Docker, and no key material is checked in.
 */
internal object SshTestFixture {
    const val USER = "tunnel-user"
    const val PASSWORD = "not-a-real-password"
    const val PASSPHRASE = "not-a-real-passphrase"
    const val ED25519 = "ssh-ed25519"
    const val RSA = "ssh-rsa"
    const val ECDSA = "ecdsa-sha2-nistp256"

    val timeout: Duration = Duration.ofSeconds(15)

    /** How every "The SSH bastion is not trusted" message ends. */
    const val NOT_TRUSTED_ADVICE =
        " An unexpected host key can mean that the connection is intercepted: confirm the new " +
            "key with the administrator of the bastion before trusting it."
    val remote = SshdSocketAddress("db.internal", 5432)
    val options: SshConnectionOptions = SshConnectionOptions.fromAdditionalProperties(emptyMap())

    // ---- decoy home -----------------------------------------------------------------------

    /**
     * A decoy home directory with `~/.ssh/id_ed25519` and, once [writeDecoySshConfig] ran, a
     * `~/.ssh/config`. The library resolves `~/.ssh` once per JVM and caches it in static holders,
     * so `user.home` is redirected here, the holders are forced, and the property is restored, all
     * before any other library class is used: every SSH test goes through this object first. This
     * also keeps the tests away from the `~/.ssh` of whoever runs them.
     */
    val decoyHome: Path = Files.createTempDirectory("ssh-tunnel-test-home")
    val decoySsh: Path = decoyHome.resolve(".ssh")

    init {
        val realHome: String = System.getProperty("user.home")
        System.setProperty("user.home", decoyHome.toString())
        try {
            Files.createDirectory(decoySsh, ownerOnly("rwx------"))
            val keysFolder: Path = PublicKeyEntry.getDefaultKeysFolderPath()
            val configFile: Path = HostConfigEntry.getDefaultHostConfigFile()
            val watchedConfigFile: Path = DefaultConfigFileHostEntryResolver.INSTANCE.path
            check(
                keysFolder == decoySsh &&
                    configFile.startsWith(decoySsh) &&
                    watchedConfigFile.startsWith(decoySsh),
            ) {
                "The SSH library resolved the user home before the tests redirected it: " +
                    "$keysFolder, $configFile, $watchedConfigFile"
            }
        } finally {
            System.setProperty("user.home", realHome)
        }
    }

    /** The identity in `~/.ssh/id_ed25519` of the decoy home. */
    val decoyIdentity: KeyPair by lazy {
        generateKeyPair(ED25519).also { writeIdentityFile(decoySsh.resolve("id_ed25519"), it) }
    }

    /** The identity that only the `IdentityFile` line of the decoy `~/.ssh/config` names. */
    val decoyConfigIdentity: KeyPair by lazy {
        generateKeyPair(ED25519).also { writeIdentityFile(decoySsh.resolve("config_identity"), it) }
    }

    const val DECOY_HOST_ALIAS = "bastion-alias.invalid"

    /** Makes [DECOY_HOST_ALIAS] an alias of the test server at [port] in the decoy ssh config. */
    fun writeDecoySshConfig(port: Int) {
        decoyConfigIdentity
        val config: Path = decoySsh.resolve("config")
        Files.writeString(
            config,
            """
            Host $DECOY_HOST_ALIAS
                HostName 127.0.0.1
                Port $port
                IdentityFile ${decoySsh.resolve("config_identity")}
            """
                .trimIndent() + "\n",
        )
        Files.setPosixFilePermissions(config, PosixFilePermissions.fromString("rw-------"))
    }

    fun deleteDecoySshConfig() {
        Files.deleteIfExists(decoySsh.resolve("config"))
    }

    private fun ownerOnly(permissions: String) =
        PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString(permissions))

    private fun writeIdentityFile(file: Path, keyPair: KeyPair) {
        Files.createFile(file, ownerOnly("rw-------"))
        Files.writeString(file, PrivateKeys.openSsh(keyPair))
    }

    // ---- keys and certificates ------------------------------------------------------------

    fun generateKeyPair(keyType: String): KeyPair =
        when (keyType) {
            ED25519 -> KeyUtils.generateKeyPair(ED25519, 256)
            RSA -> KeyUtils.generateKeyPair(RSA, 2048)
            ECDSA -> KeyUtils.generateKeyPair(ECDSA, 256)
            else -> throw IllegalArgumentException(keyType)
        }

    private val keyPairs = ConcurrentHashMap<String, KeyPair>()

    /** A key pair by name, generated on first use: `key("host", RSA)`. */
    fun key(name: String, keyType: String = ED25519): KeyPair =
        keyPairs.computeIfAbsent("$name/$keyType") { generateKeyPair(keyType) }

    /** `ssh-ed25519 AAAA...`, as in a `.pub` file or in the output of `ssh-keyscan`. */
    fun publicKeyLine(key: PublicKey): String = PublicKeyEntry.toString(key)

    fun publicKeyLine(keyPair: KeyPair): String = publicKeyLine(keyPair.public)

    fun fingerprint(key: PublicKey): String = KeyUtils.getFingerPrint(key)

    fun fingerprint(keyPair: KeyPair): String = fingerprint(keyPair.public)

    /**
     * A `known_hosts` host field hashed as `ssh-keygen -H` does: `|1|salt|HMAC-SHA1(salt, host)`.
     */
    fun hashedHost(host: String): String {
        val salt = ByteArray(20) { it.toByte() }
        val mac = Mac.getInstance("HmacSHA1").apply { init(SecretKeySpec(salt, "HmacSHA1")) }
        val encoder = Base64.getEncoder()
        return "|1|${encoder.encodeToString(salt)}|" +
            encoder.encodeToString(mac.doFinal(host.toByteArray()))
    }

    /** What `ssh-keygen -s <ca> -h -I <id> -n <principals> -V <validity>` makes, and variations. */
    fun certificate(
        ca: KeyPair,
        hostKey: PublicKey,
        principals: List<String> = listOf("localhost"),
        validAfter: Instant = Instant.now().minusSeconds(3600),
        validBefore: Instant = Instant.now().plusSeconds(3600),
        type: OpenSshCertificate.Type = OpenSshCertificate.Type.HOST,
        criticalOptions: Map<String, String> = emptyMap(),
        signatureAlgorithm: String? = null,
        id: String = "test-certificate",
    ): OpenSshCertificate {
        val builder: OpenSshCertificateBuilder =
            when (type) {
                OpenSshCertificate.Type.HOST -> OpenSshCertificateBuilder.hostCertificate()
                OpenSshCertificate.Type.USER -> OpenSshCertificateBuilder.userCertificate()
            }
        return builder
            .publicKey(hostKey)
            .id(id)
            .serial(1L)
            .principals(principals)
            .validAfter(validAfter)
            .validBefore(validBefore)
            .criticalOptions(criticalOptions)
            .sign(ca, signatureAlgorithm)
    }

    /** `ssh-ed25519-cert-v01@openssh.com AAAA...`, as in a `-cert.pub` file. */
    fun certificateLine(certificate: OpenSshCertificate): String =
        PublicKeyEntry.toString(certificate)

    /** Presents [real] with one field replaced; its signature is left as it is. */
    class TamperedCertificate(
        private val real: OpenSshCertificate,
        private val caKey: PublicKey = real.caPubKey,
        private val signatureAlgorithm: String = real.signatureAlgorithm,
        private val certifiedKey: PublicKey = real.certPubKey,
    ) : OpenSshCertificate by real {
        override fun getCaPubKey(): PublicKey = caKey

        override fun getCertPubKey(): PublicKey = certifiedKey

        override fun getSignatureAlgorithm(): String = signatureAlgorithm
    }

    // ---- private key files ----------------------------------------------------------------

    /** Private key files in every format the SSH Private Key setting takes. */
    object PrivateKeys {
        private val bouncyCastle = BouncyCastleProvider()

        /** `-----BEGIN OPENSSH PRIVATE KEY-----`, the format `ssh-keygen` writes by default. */
        fun openSsh(keyPair: KeyPair, passphrase: String? = null): String {
            val encryption: OpenSSHKeyEncryptionContext? = passphrase?.let {
                OpenSSHKeyEncryptionContext().apply {
                    password = it
                    cipherType = "256"
                }
            }
            val out = ByteArrayOutputStream()
            OpenSSHKeyPairResourceWriter.INSTANCE.writePrivateKey(keyPair, "test", encryption, out)
            return out.toString(Charsets.UTF_8)
        }

        /**
         * `-----BEGIN RSA PRIVATE KEY-----` or `-----BEGIN EC PRIVATE KEY-----`, what `ssh-keygen
         * -m PEM` and `openssl genrsa` or `openssl ecparam -genkey` write; with a passphrase, with
         * `Proc-Type` and `DEK-Info` headers.
         */
        fun legacyPem(keyPair: KeyPair, passphrase: String? = null): String = pem { writer ->
            val key: PrivateKey = openSslCompatible(keyPair.private)
            if (passphrase == null) {
                writer.writeObject(key)
            } else {
                val encryptor =
                    JcePEMEncryptorBuilder("AES-128-CBC")
                        .setProvider(bouncyCastle)
                        .build(passphrase.toCharArray())
                writer.writeObject(key, encryptor)
            }
        }

        /**
         * `-----BEGIN PRIVATE KEY-----` or, with a passphrase, `-----BEGIN ENCRYPTED PRIVATE
         * KEY-----`: what `openssl genpkey` and `ssh-keygen -m PKCS8` write.
         */
        fun pkcs8(keyPair: KeyPair, passphrase: String? = null): String = pem { writer ->
            val key: PrivateKey = openSslCompatible(keyPair.private)
            if (passphrase == null) {
                writer.writeObject(JcaPKCS8Generator(key, null))
            } else {
                val encryptor =
                    JceOpenSSLPKCS8EncryptorBuilder(PKCS8Generator.AES_256_CBC)
                        .setProvider(bouncyCastle)
                        .setPassword(passphrase.toCharArray())
                        .build()
                writer.writeObject(JcaPKCS8Generator(key, encryptor))
            }
        }

        /**
         * An EC key in PKCS#8 whose curve is spelled out as explicit parameters instead of being
         * named by its OID. `ssh-keygen -m PEM` and `-m PKCS8` write EC keys like this when built
         * against LibreSSL, as on macOS; the SSH library does not read them.
         */
        fun pkcs8EcWithExplicitCurveParameters(keyPair: KeyPair): String {
            val named = PrivateKeyInfo.getInstance(openSslCompatible(keyPair.private).encoded)
            val curveOid = ASN1ObjectIdentifier.getInstance(named.privateKeyAlgorithm.parameters)
            val explicit = X962Parameters(ECNamedCurveTable.getByOID(curveOid))
            val sec1 = org.bouncycastle.asn1.sec.ECPrivateKey.getInstance(named.parsePrivateKey())
            val privateKey =
                org.bouncycastle.asn1.sec.ECPrivateKey(
                    (keyPair.private as ECPrivateKey).params.order.bitLength(),
                    sec1.key,
                    sec1.publicKey ?: DERBitString(ByteArray(0)),
                    explicit,
                )
            val info =
                PrivateKeyInfo(
                    AlgorithmIdentifier(X9ObjectIdentifiers.id_ecPublicKey, explicit),
                    privateKey,
                )
            return pem { it.writeObject(PemObject("PRIVATE KEY", info.encoded)) }
        }

        /**
         * The JDK leaves the optional curve name and public key out of the SEC1 structure of an EC
         * private key; OpenSSL and OpenSSH write both, and the SSH library expects them. Going
         * through BouncyCastle's key factory gives the encoding that the real tools produce.
         */
        private fun openSslCompatible(key: PrivateKey): PrivateKey =
            if (key is ECPrivateKey) {
                KeyFactory.getInstance("EC", bouncyCastle)
                    .generatePrivate(PKCS8EncodedKeySpec(key.encoded))
            } else {
                key
            }

        private fun pem(write: (JcaPEMWriter) -> Unit): String {
            val text = StringWriter()
            JcaPEMWriter(text).use(write)
            return text.toString()
        }
    }

    // ---- server ---------------------------------------------------------------------------

    /** The in-process bastion, and what it saw. */
    class Server(val sshd: SshServer) : AutoCloseable {
        /** Host keys; can be replaced while the server runs, which the next key exchange sees. */
        @Volatile var hostKeys: List<KeyPair> = emptyList()
        @Volatile var acceptedUserKeys: List<PublicKey> = emptyList()
        @Volatile var acceptPassword: Boolean = true

        /** Host certificates; can be replaced while the server runs, as [hostKeys] can. */
        @Volatile var certificates: List<OpenSshCertificate> = emptyList()

        /** Every password a client presented, by any authentication method, in order. */
        val passwordAttempts = CopyOnWriteArrayList<String>()

        /** Every public key a client offered for user authentication, in order. */
        val offeredKeys = CopyOnWriteArrayList<PublicKey>()

        /** Every user name a client tried to log in with. */
        val userNames = CopyOnWriteArrayList<String>()

        /** Number of connections that got as far as an SSH session. */
        val sessions = AtomicInteger()

        /** The host key algorithm of every completed key exchange, re-exchanges included. */
        val hostKeyAlgorithms = CopyOnWriteArrayList<String>()

        val port: Int
            get() = sshd.port

        /** Starts a key re-exchange from the server side and waits for its outcome. */
        fun reExchangeKeys() {
            val sessions = sshd.activeSessions
            val expected: Int = hostKeyAlgorithms.size + sessions.size
            sessions.forEach { it.reExchangeKeys().verify(timeout) }
            // The session event that records the exchange can arrive after the future completes.
            val deadline: Long = System.nanoTime() + timeout.toNanos()
            while (hostKeyAlgorithms.size < expected && System.nanoTime() < deadline) {
                Thread.sleep(10)
            }
        }

        /**
         * Ends every SSH session from the server side, as a bastion does that restarts or that
         * drops idle sessions, and waits until they are closed. The server keeps listening.
         */
        fun killSessions() {
            sshd.activeSessions.map { it.close(true) }.forEach { it.await(timeout) }
        }

        override fun close() {
            sshd.stop(true)
        }
    }

    /** @param port the port to listen on; 0 for any free port */
    fun startServer(
        hostKeys: List<KeyPair>,
        certificates: List<OpenSshCertificate> = emptyList(),
        port: Int = 0,
        configure: SshServer.() -> Unit = {},
    ): Server {
        val sshd: SshServer = SshServer.setUpDefaultServer()
        val server = Server(sshd)
        server.hostKeys = hostKeys
        server.certificates = certificates
        sshd.host = "127.0.0.1"
        sshd.port = port
        sshd.keyPairProvider = KeyPairProvider { server.hostKeys }
        if (certificates.isNotEmpty()) {
            sshd.hostKeyCertificateProvider = HostKeyCertificateProvider { server.certificates }
        }
        sshd.setPasswordAuthenticator { username, password, _ ->
            server.userNames.add(username)
            server.passwordAttempts.add(password)
            server.acceptPassword && username == USER && password == PASSWORD
        }
        sshd.setPublickeyAuthenticator { username, key, _ ->
            server.userNames.add(username)
            server.offeredKeys.add(key)
            username == USER && server.acceptedUserKeys.any { KeyUtils.compareKeys(it, key) }
        }
        sshd.forwardingFilter = AcceptAllForwardingFilter.INSTANCE
        sshd.addSessionListener(
            object : SessionListener {
                override fun sessionCreated(session: Session) {
                    server.sessions.incrementAndGet()
                }

                override fun sessionEvent(session: Session, event: SessionListener.Event) {
                    if (event == SessionListener.Event.KeyEstablished) {
                        server.hostKeyAlgorithms.add(
                            session.getNegotiatedKexParameter(KexProposalOption.SERVERKEYS),
                        )
                    }
                }
            },
        )
        sshd.configure()
        sshd.start()
        return server
    }

    // ---- client ---------------------------------------------------------------------------

    fun passwordMethod(
        server: Server,
        host: String = "localhost",
        user: String = USER,
        password: String = PASSWORD,
    ) = SshPasswordAuthTunnelMethod(host, server.port, user, password)

    fun keyMethod(
        server: Server,
        key: String,
        host: String = "localhost",
        user: String = USER,
    ) = SshKeyAuthTunnelMethod(host, server.port, user, key)

    /** Opens a tunnel session through the internal entry point, with explicit trust settings. */
    fun open(
        server: Server,
        trust: SshTrustSettings = SshTrustSettings.NONE,
        method: SshTunnelMethodConfiguration = passwordMethod(server),
    ): TunnelSession = openTunnelSession(remote, method, options, trust)

    /**
     * Opens a tunnel to [remote] through the old public entry point, runs [block] and closes the
     * manager of the tunnel. Closing the session would not: a tunnel that a test leaves open is
     * re-established for as long as the JVM runs, once its bastion is gone.
     */
    fun <T> withTunnelSession(
        method: SshTunnelMethodConfiguration,
        block: (TunnelSession) -> T,
    ): T =
        try {
            block(createTunnelSession(remote, method, options))
        } finally {
            SshTunnelManager.of(remote.hostName, remote.port, method, options).close()
        }

    // ---- tunnelled traffic ----------------------------------------------------------------

    /** A TCP server that sends back what it receives: the "database" behind the bastion. */
    class EchoServer : AutoCloseable {
        private val serverSocket = ServerSocket(0, 50, InetAddress.getLoopbackAddress())

        /** Number of connections that arrived, each of them through a tunnel. */
        val connections = AtomicInteger()

        val port: Int
            get() = serverSocket.localPort

        /** What a tunnel to this server is configured with as the database address. */
        val address: SshdSocketAddress
            get() = SshdSocketAddress("127.0.0.1", port)

        init {
            daemon("ssh-test-echo-accept") {
                while (true) {
                    val socket: Socket =
                        try {
                            serverSocket.accept()
                        } catch (_: IOException) {
                            break
                        }
                    connections.incrementAndGet()
                    daemon("ssh-test-echo") {
                        try {
                            socket.use { it.getInputStream().copyTo(it.getOutputStream()) }
                        } catch (_: IOException) {
                            // The peer went away.
                        }
                    }
                }
            }
        }

        override fun close() {
            serverSocket.close()
        }
    }

    /**
     * The network between the client and the bastion at [targetPort]: a TCP relay on a loopback
     * port of its own, which the tunnel is configured with as the bastion port. It can stop
     * relaying in the ways a network does, and its listening port stays bound all the while, so no
     * test has to start a server on a port that it remembers.
     */
    class Network(private val targetPort: Int) : AutoCloseable {
        enum class Mode {
            /** Connections are relayed to the bastion. */
            UP,

            /** Connections are accepted and closed at once: the bastion is down. */
            DOWN,

            /** Connections are accepted and nothing ever answers: packets are dropped. */
            SILENT,
        }

        /** What happens to connections that arrive from now on. */
        @Volatile var mode: Mode = Mode.UP

        private val listener = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
        private val relays = CopyOnWriteArrayList<Relay>()
        private val unanswered = CopyOnWriteArrayList<Socket>()

        val port: Int
            get() = listener.localPort

        init {
            daemon("ssh-test-network-accept") {
                while (true) {
                    val client: Socket =
                        try {
                            listener.accept()
                        } catch (_: IOException) {
                            break
                        }
                    when (mode) {
                        Mode.UP ->
                            try {
                                relays.add(Relay(client, Socket("127.0.0.1", targetPort)))
                            } catch (_: IOException) {
                                client.close()
                            }
                        Mode.DOWN -> client.close()
                        Mode.SILENT -> unanswered.add(client)
                    }
                }
            }
        }

        /** The bastion goes down: open connections end, and new ones are closed at once. */
        fun goDown() {
            mode = Mode.DOWN
            cutOpenConnections()
        }

        /** Ends the connections that are open now, as a reset does. */
        fun cutOpenConnections() {
            relays.forEach { it.close() }
        }

        /**
         * The connections that are open now lose every packet from here on, in both directions, and
         * are not closed: what a firewall does when it forgets a connection.
         */
        fun loseOpenConnections() {
            relays.forEach { it.losing = true }
        }

        override fun close() {
            listener.close()
            relays.forEach { it.close() }
            unanswered.forEach { it.close() }
        }

        private class Relay(private val client: Socket, private val bastion: Socket) {
            @Volatile var losing: Boolean = false

            init {
                daemon("ssh-test-network-relay") { copy(client, bastion) }
                daemon("ssh-test-network-relay") { copy(bastion, client) }
            }

            private fun copy(from: Socket, to: Socket) {
                val buffer = ByteArray(16 * 1024)
                try {
                    while (true) {
                        val read: Int = from.getInputStream().read(buffer)
                        if (read < 0) break
                        if (!losing) {
                            to.getOutputStream().write(buffer, 0, read)
                            to.getOutputStream().flush()
                        }
                    }
                } catch (_: IOException) {
                    // One side went away.
                }
                if (!losing) close()
            }

            fun close() {
                client.close()
                bastion.close()
            }
        }
    }

    private fun daemon(name: String, block: () -> Unit) {
        Thread(block, name).apply { isDaemon = true }.start()
    }

    /**
     * Sends [message] to [endpoint] and returns what comes back, or null when the endpoint does not
     * answer: nothing listens, or the connection is closed before the answer is complete.
     */
    fun roundTrip(endpoint: SshTunnelEndpoint, message: String = "ping"): String? =
        try {
            Socket().use { socket ->
                socket.connect(InetSocketAddress(endpoint.host, endpoint.port), 5_000)
                socket.soTimeout = 5_000
                val sent: ByteArray = message.toByteArray()
                socket.getOutputStream().write(sent)
                socket.getOutputStream().flush()
                val received: ByteArray = socket.getInputStream().readNBytes(sent.size)
                String(received).takeIf { received.size == sent.size }
            }
        } catch (_: IOException) {
            null
        }

    /** True when nothing listens on the loopback [port]: a new server socket can take it. */
    fun isFree(port: Int): Boolean =
        try {
            ServerSocket(port, 1, InetAddress.getLoopbackAddress()).close()
            true
        } catch (_: IOException) {
            false
        }

    /**
     * Polls [condition] until it holds and fails when it does not within [timeout]. Tests wait with
     * this, never with a fixed sleep: what they wait for happens on other threads.
     */
    fun await(what: String, condition: () -> Boolean) {
        val deadline: Long = System.nanoTime() + timeout.toNanos()
        while (!condition()) {
            if (System.nanoTime() > deadline) {
                throw AssertionError("Timed out after $timeout waiting until $what")
            }
            Thread.sleep(10)
        }
    }

    /**
     * The threads of SSH clients that are alive and not in [before]: the timer and I/O threads that
     * carry the client's name, and the acceptor, connector and processor threads of the I/O
     * library, which do not. The in-process server has threads of the last kind while it serves a
     * session, so this is empty only when the sessions of the clients are gone on both sides.
     */
    fun sshThreadsSince(before: Set<Thread>): List<String> =
        (Thread.getAllStackTraces().keys - before)
            .filter { it.isAlive && SSH_CLIENT_THREAD.containsMatchIn(it.name) }
            .map { it.name }
            .sorted()

    fun liveThreads(): Set<Thread> = Thread.getAllStackTraces().keys.toSet()

    private val SSH_CLIENT_THREAD =
        Regex("sshd-SshClient|NioSocketAcceptor|NioSocketConnector|MinaProcessor")

    // ---- logs -----------------------------------------------------------------------------

    /**
     * Collects the log events of the SSH tunnel code while it is open.
     *
     * It can also stand in for a standard output that nobody reads: from [blockOutput] to
     * [unblockOutput], a log call of the SSH tunnel code does not return, as a log call of a
     * connector does not while its output is not read. Such a call is listed by [blockedCalls] at
     * once, and by [all] only when it has returned.
     */
    class LogCapture : AutoCloseable {
        private val events = CopyOnWriteArrayList<Pair<Level, String>>()
        private val blocked = CopyOnWriteArrayList<String>()
        @Volatile private var outputBlock: CountDownLatch? = null
        private val context = LogManager.getContext(false) as LoggerContext
        private val appender =
            object :
                AbstractAppender(
                    "ssh-test-capture-${System.nanoTime()}",
                    null,
                    null,
                    true,
                    Property.EMPTY_ARRAY,
                ) {
                override fun append(event: LogEvent) {
                    if (event.loggerName.startsWith("io.airbyte.cdk.ssh")) {
                        val level: Level = event.level
                        val message: String = event.message.formattedMessage
                        outputBlock?.let {
                            blocked.add(message)
                            awaitUnblocked(it)
                        }
                        events.add(level to message)
                    }
                }
            }

        init {
            appender.start()
            context.configuration.rootLogger.addAppender(appender, Level.ALL, null)
            context.updateLoggers()
        }

        fun warnings(): List<String> = events.filter { it.first == Level.WARN }.map { it.second }

        /** The messages of the log calls that have returned, in order. */
        fun all(): List<String> = events.map { it.second }

        /** The messages of the log calls that were made since [blockOutput], returned or not. */
        fun blockedCalls(): List<String> = blocked.toList()

        /** From here on, a log call of the SSH tunnel code does not return. */
        fun blockOutput() {
            outputBlock = CountDownLatch(1)
        }

        /** The log calls that did not return do so now, and log calls return at once again. */
        fun unblockOutput() {
            outputBlock?.countDown()
            outputBlock = null
        }

        /** A thread that is interrupted goes on waiting, and is interrupted when it returns. */
        private fun awaitUnblocked(block: CountDownLatch) {
            var interrupted = false
            while (true) {
                try {
                    block.await()
                    break
                } catch (_: InterruptedException) {
                    interrupted = true
                }
            }
            if (interrupted) Thread.currentThread().interrupt()
        }

        override fun close() {
            unblockOutput()
            context.configuration.rootLogger.removeAppender(appender.name)
            context.updateLoggers()
            appender.stop()
        }
    }
}
