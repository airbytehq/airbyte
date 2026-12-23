/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.cdk.security.material

import io.airbyte.cdk.security.certs.TestCertificateAuthority
import io.airbyte.cdk.security.material.MaterialTestSupport.subjects
import io.airbyte.cdk.security.pem.PemTestSupport
import io.airbyte.cdk.security.pem.PemTestSupport.assertConfigError
import io.airbyte.cdk.security.pem.PemTestSupport.assertSystemError
import io.airbyte.cdk.security.pem.TrailingContent
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.security.cert.X509Certificate
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

class TrustMaterialTest {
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

    @Test
    fun `holds every certificate of the content in order`() {
        val trust = TrustMaterial.fromPem(BUNDLE, SETTING)
        assertEquals(SUBJECTS, subjects(trust.certificates))
        assertEquals("TrustMaterial(certificates=3)", trust.toString())
    }

    @ParameterizedTest
    @ValueSource(strings = ["", " ", "\n \t\r\n"])
    fun `a blank setting is not configured`(content: String) {
        assertNull(TrustMaterial.fromPemOrNull(content, SETTING))
        assertNull(TrustMaterial.fromPemOrNull(null, SETTING))
        assertConfigError(NO_CERTIFICATE) { TrustMaterial.fromPem(content, SETTING) }
    }

    @Test
    fun `a setting with content is read or refused`() {
        assertEquals(
            SUBJECTS,
            subjects(TrustMaterial.fromPemOrNull(BUNDLE, SETTING)!!.certificates),
        )
        val garbage = "not-a-certificate-must-stay-private"
        assertConfigError(NO_CERTIFICATE, listOf(garbage)) {
            TrustMaterial.fromPemOrNull(garbage, SETTING)
        }
    }

    @Test
    fun `the trailing content policy is the caller's choice`() {
        val content = FIRST + "note-that-is-not-a-certificate\n"
        val message = "CA certificate: content after certificate 1 is not a certificate."
        assertConfigError(message, listOf(content)) { TrustMaterial.fromPem(content, SETTING) }
        assertConfigError(message, listOf(content)) {
            TrustMaterial.fromPemOrNull(content, SETTING)
        }
        val ignoring = TrailingContent.IGNORE_AND_WARN
        assertEquals(1, TrustMaterial.fromPem(content, SETTING, ignoring).certificates.size)
        assertEquals(
            1,
            TrustMaterial.fromPemOrNull(content, SETTING, ignoring)!!.certificates.size,
        )
    }

    @Test
    fun `the in-memory key store has one certificate entry per certificate`() {
        val trust = TrustMaterial.fromPem(BUNDLE, SETTING)
        val keyStore = trust.toKeyStore()
        assertEquals("PKCS12", keyStore.type)
        assertEquals(
            listOf("certificate-0", "certificate-1", "certificate-2"),
            keyStore.aliases().toList().sorted(),
        )
        trust.certificates.forEachIndexed { index, certificate ->
            assertTrue(keyStore.isCertificateEntry("certificate-$index"))
            assertEquals(certificate, keyStore.getCertificate("certificate-$index"))
        }
    }

    @Test
    fun `the PEM file holds every certificate and reads back with the JDK`() {
        val trust = TrustMaterial.fromPem("leading text\n$BUNDLE", SETTING)
        val file = trust.toPemFile(files)
        assertTrue(file.isAbsolute)
        assertTrue(file.fileName.toString().endsWith(".crt"))
        assertEquals(trust.certificates, MaterialTestSupport.readCertificates(file))
        // Re-encoded: only the certificates, with Unix line ends.
        val text = Files.readString(file, StandardCharsets.US_ASCII)
        assertFalse(text.contains("leading text"))
        assertFalse(text.contains("\r"))
        assertEquals(3, Regex("-----BEGIN CERTIFICATE-----\n").findAll(text).count())
        assertTrue(text.lines().all { it.length <= 64 })
        assertTrue(text.endsWith("-----END CERTIFICATE-----\n"))
    }

    @Test
    fun `the key store file opens with its type and password`() {
        val trust = TrustMaterial.fromPem(BUNDLE, SETTING)
        val file = trust.toKeyStoreFile(files)
        assertEquals("PKCS12", file.type)
        assertTrue(file.path.isAbsolute)
        assertTrue(file.path.fileName.toString().endsWith(".p12"))

        val keyStore = MaterialTestSupport.open(file)
        val stored =
            keyStore.aliases().toList().sorted().map {
                assertTrue(keyStore.isCertificateEntry(it))
                keyStore.getCertificate(it) as X509Certificate
            }
        assertEquals(trust.certificates, stored)
    }

    @Test
    fun `the suffix of each file is the caller's choice`() {
        val trust = TrustMaterial.fromPem(FIRST, SETTING)
        assertTrue(trust.toPemFile(files, suffix = ".pem").fileName.toString().endsWith(".pem"))
        val store = trust.toKeyStoreFile(files, suffix = ".pfx")
        assertTrue(store.path.fileName.toString().endsWith(".pfx"))
        assertEquals(1, MaterialTestSupport.open(store).size())
    }

    @Test
    fun `the same certificates give the same files and password`() {
        val first = TrustMaterial.fromPem(BUNDLE, SETTING)
        // The same certificates in another layout of the text.
        val second =
            TrustMaterial.fromPem("comment\n" + BUNDLE.replace("\n", "\r\n"), "Other title")

        val store = first.toKeyStoreFile(files)
        assertSame(store, first.toKeyStoreFile(files))
        assertSame(store, second.toKeyStoreFile(files))
        assertEquals(store.password.reveal(), second.toKeyStoreFile(files).password.reveal())
        val pem = first.toPemFile(files)
        assertEquals(pem, first.toPemFile(files))
        assertEquals(pem, second.toPemFile(files))
        assertEquals(setOf(store.path, pem), files.paths().toSet())
    }

    @Test
    fun `other certificates, another order or another suffix give other files`() {
        val bundle = TrustMaterial.fromPem(BUNDLE, SETTING)
        val stores =
            listOf(
                bundle.toKeyStoreFile(files),
                bundle.toKeyStoreFile(files, suffix = ".pfx"),
                TrustMaterial.fromPem(FIRST, SETTING).toKeyStoreFile(files),
                TrustMaterial.fromPem(THIRD + SECOND + FIRST, SETTING).toKeyStoreFile(files),
            )
        assertEquals(4, stores.map { it.path }.toSet().size)
        assertEquals(4, stores.map { it.password.reveal() }.toSet().size)
        assertNotEquals(bundle.toPemFile(files), bundle.toPemFile(files, suffix = ".pem"))
        assertEquals(6, files.paths().size)
    }

    @Test
    fun `each set of files has its own copy`() {
        val other = MaterialTestSupport.files(parent)
        try {
            val trust = TrustMaterial.fromPem(BUNDLE, SETTING)
            val here = trust.toKeyStoreFile(files)
            val there = trust.toKeyStoreFile(other)
            assertNotEquals(here.path, there.path)
            assertNotEquals(here.password.reveal(), there.password.reveal())
        } finally {
            MaterialTestSupport.dispose(other)
        }
    }

    @Test
    fun `the files are owner only`() {
        MaterialTestSupport.assumePosix()
        val trust = TrustMaterial.fromPem(BUNDLE, SETTING)
        MaterialTestSupport.assertOwnerOnly(trust.toPemFile(files))
        MaterialTestSupport.assertOwnerOnly(trust.toKeyStoreFile(files).path)
    }

    @Test
    fun `several threads get one file`() {
        val trust = TrustMaterial.fromPem(BUNDLE, SETTING)
        val stores = MaterialTestSupport.together(16) { trust.toKeyStoreFile(files) }
        val pems = MaterialTestSupport.together(16) { trust.toPemFile(files) }
        assertEquals(1, stores.map { System.identityHashCode(it) }.toSet().size)
        assertEquals(1, pems.toSet().size)
        assertEquals(2, files.paths().size)
        assertNotNull(MaterialTestSupport.open(stores.first()).getCertificate("certificate-2"))
    }

    @Test
    fun `a file that cannot be written is a system error that names the setting`() {
        val nowhere = MaterialTestSupport.files(parent.resolve("missing").resolve("directory"))
        val trust = TrustMaterial.fromPem(BUNDLE, SETTING)
        val message = "Cannot write a temporary file for CA certificate."
        val pem =
            assertSystemError(message, listOf(BUNDLE), cause = IOException::class.java) {
                trust.toPemFile(nowhere)
            }
        val store =
            assertSystemError(message, listOf(BUNDLE), cause = IOException::class.java) {
                trust.toKeyStoreFile(nowhere)
            }
        for (error in listOf(pem, store)) {
            assertFalse(error.message!!.contains(parent.toString()))
        }
        assertEquals(emptyList<Path>(), nowhere.paths())
    }

    @Test
    fun `printing never shows a certificate, a path or a password`() {
        val trust = TrustMaterial.fromPem(BUNDLE, SETTING)
        val store = trust.toKeyStoreFile(files)
        assertEquals("KeyStoreFile(type=PKCS12)", store.toString())
        val printed = "$trust $store ${store.password} ${listOf(trust, store)}"
        PemTestSupport.assertNothingShown(
            printed,
            inputs = listOf(BUNDLE),
            secrets = listOf(store.password.reveal(), store.path.toString(), parent.toString()),
        )
    }

    companion object {
        private const val SETTING = "CA certificate"
        private const val NO_CERTIFICATE =
            "CA certificate: no certificate found. " +
                "Paste one or more PEM certificates (-----BEGIN CERTIFICATE-----)."
        private val SUBJECTS = listOf("CN=First CA", "CN=Second CA", "CN=Third CA")
        private val FIRST = TestCertificateAuthority("First CA").certificatePem
        private val SECOND = TestCertificateAuthority("Second CA").certificatePem
        private val THIRD = TestCertificateAuthority("Third CA").certificatePem
        private val BUNDLE = FIRST + SECOND + THIRD
    }
}
