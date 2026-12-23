/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.cdk.security.material

import io.airbyte.cdk.security.certs.KeyAlgorithm
import io.airbyte.cdk.security.certs.KeyFormat
import io.airbyte.cdk.security.certs.TestCertificateAuthority
import io.airbyte.cdk.security.certs.TestIdentity
import io.airbyte.cdk.security.material.MaterialTestSupport.subjects
import io.airbyte.cdk.security.pem.PemTestSupport
import io.airbyte.cdk.security.pem.PemTestSupport.assertConfigError
import io.airbyte.cdk.security.pem.PemTestSupport.assertSystemError
import java.io.IOException
import java.math.BigInteger
import java.nio.file.Files
import java.nio.file.Path
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.UnrecoverableKeyException
import java.security.cert.X509Certificate
import java.time.Instant
import java.util.Date
import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource

class ClientIdentityTest {
    @TempDir lateinit var parent: Path
    private lateinit var files: PrivateMaterialFiles

    @BeforeEach
    fun createFiles() {
        files = MaterialTestSupport.files(parent)
    }

    @AfterEach
    fun removeFiles() {
        MaterialTestSupport.dispose(files)
    }

    @ParameterizedTest
    @EnumSource(KeyAlgorithm::class)
    fun `a key and its certificate make an identity`(algorithm: KeyAlgorithm) {
        val client = CLIENTS.getValue(algorithm)
        val identity = identity(client)

        assertTrue(PemTestSupport.isPair(identity.privateKey, client.certificate.publicKey))
        assertEquals(listOf(client.certificate), identity.certificateChain)
        assertEquals(
            "ClientIdentity(algorithm=${identity.privateKey.algorithm}, chain=1)",
            identity.toString(),
        )
        assertTrue(identity.privateKey.algorithm in setOf("RSA", "EC", "EdDSA", "Ed25519"))
    }

    @ParameterizedTest
    @EnumSource(KeyAlgorithm::class)
    fun `an encrypted key is opened with its passphrase`(algorithm: KeyAlgorithm) {
        val client = CLIENTS.getValue(algorithm)
        val keyPem = client.keyPem(KeyFormat.PKCS8_ENCRYPTED, PASSPHRASE)
        val identity =
            ClientIdentity.fromPem(
                client.chainPem,
                CERTIFICATE_SETTING,
                keyPem,
                KEY_SETTING,
                PASSPHRASE.toCharArray(),
                PASSPHRASE_SETTING,
            )
        assertTrue(PemTestSupport.isPair(identity.privateKey, client.certificate.publicKey))

        assertConfigError(
            "Client key password: the passphrase does not open the private key.",
            listOf(keyPem, client.chainPem),
            listOf("not-the-passphrase", PASSPHRASE),
        ) {
            ClientIdentity.fromPem(
                client.chainPem,
                CERTIFICATE_SETTING,
                keyPem,
                KEY_SETTING,
                "not-the-passphrase".toCharArray(),
                PASSPHRASE_SETTING,
            )
        }
        assertConfigError(
            "Client key: the private key is encrypted. " +
                "Enter its passphrase in Client key password.",
            listOf(keyPem, client.chainPem),
            listOf(PASSPHRASE),
        ) {
            ClientIdentity.fromPem(
                client.chainPem,
                CERTIFICATE_SETTING,
                keyPem,
                KEY_SETTING,
                keyPassphraseSetting = PASSPHRASE_SETTING,
            )
        }
    }

    @Test
    fun `a DSA key and its certificate make an identity`() {
        val pair = KeyPairGenerator.getInstance("DSA").apply { initialize(2048) }.generateKeyPair()
        val name = X500Name("CN=dsa-client")
        val now = Instant.now()
        val certificate =
            JcaX509v3CertificateBuilder(
                    name,
                    BigInteger.ONE,
                    Date.from(now.minusSeconds(60)),
                    Date.from(now.plusSeconds(3600)),
                    name,
                    pair.public,
                )
                .build(JcaContentSignerBuilder("SHA256withDSA").build(pair.private))
        val identity =
            ClientIdentity.fromPem(
                PemTestSupport.pem("CERTIFICATE", certificate.encoded),
                CERTIFICATE_SETTING,
                PemTestSupport.pem("PRIVATE KEY", pair.private.encoded),
                KEY_SETTING,
            )
        assertEquals("ClientIdentity(algorithm=DSA, chain=1)", identity.toString())
        val keyStore = MaterialTestSupport.open(identity.toKeyStoreFile(files = files))
        assertTrue(keyStore.isKeyEntry("client"))
        assertEquals(pair.public, keyStore.getCertificate("client").publicKey)
    }

    @Test
    fun `a key that does not belong to the certificate is refused`() {
        val message =
            "Client key: the private key does not belong to the certificate in Client certificate."
        val otherKeyOfTheSameAlgorithm = AUTHORITY.client("other", KeyAlgorithm.EC_P256)
        val pairs =
            listOf(
                EC to otherKeyOfTheSameAlgorithm,
                EC to RSA,
                RSA to EC,
                RSA to ED25519,
                ED25519 to EC,
                RSA to AUTHORITY.client("other", KeyAlgorithm.RSA_2048),
                ED25519 to AUTHORITY.client("other", KeyAlgorithm.ED25519),
            )
        for ((certificateOf, keyOf) in pairs) {
            val keyPem = keyOf.keyPem()
            assertConfigError(message, listOf(keyPem, certificateOf.chainPem)) {
                ClientIdentity.fromPem(
                    certificateOf.chainPem,
                    CERTIFICATE_SETTING,
                    keyPem,
                    KEY_SETTING,
                )
            }
        }
    }

    @Test
    fun `the key must belong to the first certificate of the chain`() {
        // The chain in the wrong order: the issuer first.
        val reversed = INTERMEDIATE.certificatePem + CHAINED.certificatePem
        assertConfigError(
            "Client key: the private key does not belong to the certificate in Client certificate.",
            listOf(reversed),
        ) {
            ClientIdentity.fromPem(reversed, CERTIFICATE_SETTING, CHAINED.keyPem(), KEY_SETTING)
        }
    }

    @Test
    fun `a chain of two is kept in order`() {
        val identity = identity(CHAINED)
        assertEquals(
            listOf("CN=chained-client", "CN=Issuing CA"),
            subjects(identity.certificateChain),
        )
        assertEquals("ClientIdentity(algorithm=EC, chain=2)", identity.toString())

        val stored =
            identity.toKeyStore("client", "entry".toCharArray()).getCertificateChain("client")
        assertEquals(identity.certificateChain, stored.toList())
        val written = MaterialTestSupport.open(identity.toKeyStoreFile(files = files))
        assertEquals(identity.certificateChain, written.getCertificateChain("client").toList())
    }

    @Test
    fun `certificates that are not a chain are refused`() {
        val unrelated = TestCertificateAuthority("Unrelated CA").certificatePem
        val contents =
            listOf(
                // The root instead of the issuer.
                CHAINED.certificatePem + AUTHORITY.certificatePem,
                CHAINED.chainPem + unrelated,
                EC.certificatePem + unrelated,
            )
        for (content in contents) {
            assertConfigError(
                "Client certificate: the certificates are not a chain. Paste the client " +
                    "certificate first, then the certificate of its issuer, and so on.",
                listOf(content),
            ) {
                ClientIdentity.fromPem(
                    content,
                    CERTIFICATE_SETTING,
                    (if (content.startsWith(EC.certificatePem)) EC else CHAINED).keyPem(),
                    KEY_SETTING,
                )
            }
        }
    }

    @Test
    fun `an issuer with the right name and another key is refused`() {
        // Two authorities with one name: the names of the chain fit, the signature does not.
        val sameName = TestCertificateAuthority("Root CA")
        val content = EC.certificatePem + sameName.certificatePem
        assertConfigError(
            "Client certificate: the certificates are not a chain. Paste the client " +
                "certificate first, then the certificate of its issuer, and so on.",
            listOf(content),
        ) {
            ClientIdentity.fromPem(content, CERTIFICATE_SETTING, EC.keyPem(), KEY_SETTING)
        }
        // The control: the same certificate with the authority that signed it.
        val chain =
            ClientIdentity.fromPem(
                    EC.certificatePem + AUTHORITY.certificatePem,
                    CERTIFICATE_SETTING,
                    EC.keyPem(),
                    KEY_SETTING,
                )
                .certificateChain
        assertEquals(2, chain.size)
        assertEquals(
            AUTHORITY.certificate.subjectX500Principal,
            sameName.certificate.subjectX500Principal,
        )
    }

    @Test
    fun `content after the certificates that is not a certificate is refused`() {
        // A file with the certificate and the key together, pasted into the certificate setting.
        val combined = EC.certificatePem + EC.keyPem()
        assertConfigError(
            "Client certificate: content after certificate 1 is not a certificate.",
            listOf(combined),
        ) {
            ClientIdentity.fromPem(combined, CERTIFICATE_SETTING, EC.keyPem(), KEY_SETTING)
        }
        // The key first: refused as well.
        val keyFirst = EC.keyPem() + EC.certificatePem
        assertConfigError(
            "Client certificate: content before the first certificate is not a certificate. " +
                "Paste only PEM certificates, each with its -----BEGIN CERTIFICATE----- and " +
                "-----END CERTIFICATE----- line.",
            listOf(keyFirst),
        ) {
            ClientIdentity.fromPem(keyFirst, CERTIFICATE_SETTING, EC.keyPem(), KEY_SETTING)
        }
        // The same file in the key setting is read: the key is the first key block in it.
        assertEquals(
            1,
            ClientIdentity.fromPem(EC.chainPem, CERTIFICATE_SETTING, combined, KEY_SETTING)
                .certificateChain
                .size,
        )
    }

    @Test
    fun `errors of the two settings name their setting`() {
        assertConfigError(
            "Client certificate: no certificate found. " +
                "Paste one or more PEM certificates (-----BEGIN CERTIFICATE-----).",
        ) {
            ClientIdentity.fromPem(EC.keyPem(), CERTIFICATE_SETTING, EC.keyPem(), KEY_SETTING)
        }
        assertConfigError("Client key: no private key found. Paste a PEM private key.") {
            ClientIdentity.fromPem(EC.chainPem, CERTIFICATE_SETTING, EC.chainPem, KEY_SETTING)
        }
    }

    @ParameterizedTest
    @EnumSource(KeyAlgorithm::class)
    fun `the in-memory key store has one key entry`(algorithm: KeyAlgorithm) {
        val client = CLIENTS.getValue(algorithm)
        val keyStore = identity(client).toKeyStore("user", "entry-password".toCharArray())

        assertEquals("PKCS12", keyStore.type)
        assertEquals(listOf("user"), keyStore.aliases().toList())
        assertTrue(keyStore.isKeyEntry("user"))
        assertEquals(client.certificate, keyStore.getCertificate("user"))
        val key = keyStore.getKey("user", "entry-password".toCharArray()) as PrivateKey
        assertTrue(PemTestSupport.isPair(key, client.certificate.publicKey))
    }

    @ParameterizedTest
    @EnumSource(KeyAlgorithm::class)
    fun `the key store file opens with its password and holds the alias`(algorithm: KeyAlgorithm) {
        val client = CLIENTS.getValue(algorithm)
        val file = identity(client).toKeyStoreFile(alias = "user", files = files, suffix = ".p12")

        assertEquals("PKCS12", file.type)
        assertTrue(file.path.isAbsolute)
        assertTrue(file.path.fileName.toString().endsWith(".p12"))
        val keyStore = MaterialTestSupport.open(file)
        assertEquals(listOf("user"), keyStore.aliases().toList())
        // The entry has the password of the store.
        val key = keyStore.getKey("user", file.password.reveal().toCharArray()) as PrivateKey
        assertTrue(PemTestSupport.isPair(key, client.certificate.publicKey))
        assertEquals(client.certificate, keyStore.getCertificate("user") as X509Certificate)

        // Another password opens neither the store nor the entry.
        assertThrows<IOException> {
            Files.newInputStream(file.path).use {
                KeyStore.getInstance("PKCS12").load(it, "another-password".toCharArray())
            }
        }
        assertThrows<UnrecoverableKeyException> {
            keyStore.getKey("user", "another-password".toCharArray())
        }
    }

    @Test
    fun `the alias and the suffix have defaults`() {
        val file = identity(EC).toKeyStoreFile(files = files)
        assertTrue(file.path.fileName.toString().endsWith(".p12"))
        assertEquals(listOf("client"), MaterialTestSupport.open(file).aliases().toList())
    }

    @Test
    fun `the key passphrase is not the password of the key store`() {
        val identity =
            ClientIdentity.fromPem(
                EC.chainPem,
                CERTIFICATE_SETTING,
                EC.keyPem(KeyFormat.LEGACY_ENCRYPTED, PASSPHRASE),
                KEY_SETTING,
                PASSPHRASE.toCharArray(),
                PASSPHRASE_SETTING,
            )
        val file = identity.toKeyStoreFile(files = files)
        assertNotEquals(PASSPHRASE, file.password.reveal())
        assertThrows<IOException> {
            Files.newInputStream(file.path).use {
                KeyStore.getInstance("PKCS12").load(it, PASSPHRASE.toCharArray())
            }
        }
    }

    @Test
    fun `the private key is not in the file in the clear`() {
        val file = identity(RSA).toKeyStoreFile(files = files)
        val content = String(Files.readAllBytes(file.path), Charsets.ISO_8859_1)
        val key = String(PemTestSupport.der(RSA.keyPem()), Charsets.ISO_8859_1)
        // Neither the whole key nor a part of its private numbers.
        assertFalse(content.contains(key))
        assertFalse(content.contains(key.substring(key.length / 2, key.length / 2 + 32)))
        assertFalse(content.contains(file.password.reveal()))
    }

    @Test
    fun `the same identity gives the same file and password`() {
        val first = identity(RSA)
        // The same key in another format, and the certificate with other line ends.
        val second =
            ClientIdentity.fromPem(
                RSA.chainPem.replace("\n", "\r\n"),
                "Other certificate title",
                RSA.keyPem(KeyFormat.LEGACY_ENCRYPTED, PASSPHRASE),
                "Other key title",
                PASSPHRASE.toCharArray(),
            )
        val file = first.toKeyStoreFile("user", files)
        assertSame(file, first.toKeyStoreFile("user", files))
        assertSame(file, second.toKeyStoreFile("user", files))
        assertEquals(file.password.reveal(), second.toKeyStoreFile("user", files).password.reveal())
        assertEquals(listOf(file.path), files.paths())
    }

    @Test
    fun `another alias, suffix or identity gives another file`() {
        val identity = identity(EC)
        val stores =
            listOf(
                identity.toKeyStoreFile("user", files),
                identity.toKeyStoreFile("client", files),
                identity.toKeyStoreFile("user", files, ".pfx"),
                identity(RSA).toKeyStoreFile("user", files),
            )
        assertEquals(4, stores.map { it.path }.toSet().size)
        assertEquals(4, stores.map { it.password.reveal() }.toSet().size)
        assertEquals(listOf("client"), MaterialTestSupport.open(stores[1]).aliases().toList())
    }

    @Test
    fun `the file is owner only`() {
        MaterialTestSupport.assumePosix()
        MaterialTestSupport.assertOwnerOnly(identity(EC).toKeyStoreFile(files = files).path)
    }

    @Test
    fun `several threads get one file`() {
        val identity = identity(EC)
        val stores = MaterialTestSupport.together(16) { identity.toKeyStoreFile("user", files) }
        assertEquals(1, stores.map { System.identityHashCode(it) }.toSet().size)
        assertEquals(1, files.paths().size)
        assertTrue(MaterialTestSupport.open(stores.first()).isKeyEntry("user"))
    }

    @Test
    fun `a file that cannot be written is a system error that names the key setting`() {
        val nowhere = MaterialTestSupport.files(parent.resolve("missing").resolve("directory"))
        val error =
            assertSystemError(
                "Cannot write a temporary file for Client key.",
                listOf(EC.keyPem(), EC.chainPem),
                cause = IOException::class.java,
            ) {
                identity(EC).toKeyStoreFile(files = nowhere)
            }
        assertFalse(error.message!!.contains(parent.toString()))
    }

    @Test
    fun `printing never shows the key, a certificate, a path or a password`() {
        val keyPem = RSA.keyPem()
        val identity = identity(RSA)
        val file = identity.toKeyStoreFile(files = files)
        assertEquals("KeyStoreFile(type=PKCS12)", file.toString())
        val printed = "$identity $file ${file.password} ${listOf(identity, file)}"
        PemTestSupport.assertNothingShown(
            printed,
            inputs = listOf(keyPem, RSA.chainPem),
            secrets = listOf(file.password.reveal(), file.path.toString(), parent.toString()),
        )
    }

    private fun identity(client: TestIdentity): ClientIdentity =
        ClientIdentity.fromPem(client.chainPem, CERTIFICATE_SETTING, client.keyPem(), KEY_SETTING)

    companion object {
        private const val CERTIFICATE_SETTING = "Client certificate"
        private const val KEY_SETTING = "Client key"
        private const val PASSPHRASE_SETTING = "Client key password"
        private const val PASSPHRASE = "correct horse battery staple"

        private val AUTHORITY = TestCertificateAuthority("Root CA")
        private val CLIENTS: Map<KeyAlgorithm, TestIdentity> =
            KeyAlgorithm.entries.associateWith { AUTHORITY.client("client-$it", it) }
        private val RSA = CLIENTS.getValue(KeyAlgorithm.RSA_2048)
        private val EC = CLIENTS.getValue(KeyAlgorithm.EC_P256)
        private val ED25519 = CLIENTS.getValue(KeyAlgorithm.ED25519)
        private val INTERMEDIATE = AUTHORITY.intermediate("Issuing CA")
        private val CHAINED = INTERMEDIATE.client("chained-client")
    }
}
