/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.cdk.security.pem

import io.airbyte.cdk.security.certs.TestCertificateAuthority
import io.airbyte.cdk.security.pem.PemTestSupport.assertConfigError
import io.airbyte.cdk.security.policy.CapturedLog
import io.airbyte.cdk.security.policy.LogCapture
import java.security.cert.X509Certificate
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import org.junit.jupiter.params.provider.ValueSource

class PemCertificatesTest {

    @Test
    fun `reads a single certificate`() {
        assertEquals(listOf("CN=First CA"), subjects(parse(FIRST)))
    }

    @Test
    fun `reads every certificate of a bundle in order`() {
        assertEquals(ALL_SUBJECTS, subjects(parse(FIRST + SECOND + THIRD)))
        assertEquals(ALL_SUBJECTS.reversed(), subjects(parse(THIRD + SECOND + FIRST)))
    }

    @Test
    fun `reads content with Windows line ends`() {
        val bundle = (FIRST + SECOND + THIRD).replace("\n", "\r\n")
        assertEquals(ALL_SUBJECTS, subjects(parse(bundle)))
    }

    @Test
    fun `skips text before the first certificate`() {
        val content = "Issued by the platform team\nsubject=CN=First CA\n\n$FIRST$SECOND"
        assertEquals(listOf("CN=First CA", "CN=Second CA"), subjects(parse(content)))
    }

    @Test
    fun `skips the text form of a certificate and comments with dashes`() {
        val textForm =
            """
            Certificate:
                Data:
                    Version: 3 (0x2)
                    Serial Number:
                        4f:1c:9a:00:d2:7e
                    Signature Algorithm: ecdsa-with-SHA256
                    Issuer: CN = First CA
                    Validity
                        Not Before: Jan  1 00:00:00 2026 GMT
            # --- begin of the bundle ---
            ---------- end of the notes ----------
            """
                .trimIndent() + "\n"
        val content = textForm + FIRST + textForm + SECOND
        assertEquals(listOf("CN=First CA", "CN=Second CA"), subjects(parse(content)))

        val warnings = mutableListOf<String>()
        PemCertificates.parse(content, SETTING, TrailingContent.IGNORE_AND_WARN) { warnings += it }
        assertEquals(emptyList<String>(), warnings)
    }

    @Test
    fun `another block before the first certificate is refused`() {
        val key = PemTestSupport.pem("PRIVATE KEY", "a-private-key-must-stay-private".toByteArray())
        val contents =
            listOf(
                PemTestSupport.pem("PUBLIC KEY", byteArrayOf(1, 2, 3)) + FIRST,
                key + FIRST,
                key + FIRST + SECOND,
                // A label that ends in CERTIFICATE and is not the one of a certificate.
                THIRD.replace("CERTIFICATE", "TRUSTED CERTIFICATE") + FIRST,
                PemTestSupport.pem("CERTIFICATE REQUEST", byteArrayOf(1, 2, 3)) + FIRST,
            )
        for (content in contents) {
            assertConfigError(BEFORE_FIRST, inputs = listOf(content)) { parse(content) }
        }
    }

    @Test
    fun `a damaged certificate block before the first certificate is refused`() {
        val contents =
            listOf(
                // A dash lost in the paste, in the first line or in both marker lines.
                THIRD.replaceFirst("-----BEGIN", "----BEGIN"),
                THIRD.replaceFirst("-----BEGIN", "----BEGIN").replaceFirst("-----END", "----END"),
                // Another case.
                THIRD.replace("BEGIN CERTIFICATE", "BEGIN Certificate"),
                THIRD.replace("-----BEGIN CERTIFICATE-----", "-----begin certificate-----")
                    .replace("-----END CERTIFICATE-----", "-----end certificate-----"),
                // What is left of a block whose first line is gone.
                THIRD.substringAfter("-----BEGIN CERTIFICATE-----"),
            )
        for (damaged in contents) {
            // The message names the two marker lines; the content lines are those of THIRD.
            assertConfigError(BEFORE_FIRST, inputs = listOf(THIRD)) { parse(damaged + FIRST) }
            assertConfigError(BEFORE_FIRST, inputs = listOf(THIRD)) {
                parse("comment\n" + damaged + FIRST + SECOND)
            }
        }
    }

    @Test
    fun `a first certificate with a damaged last line cannot be read`() {
        // The block then runs to the last line of the next certificate.
        val damaged = THIRD.replaceFirst("-----END", "----END")
        assertConfigError(CANNOT_READ_FIRST, inputs = listOf(damaged)) { parse(damaged + FIRST) }
    }

    @Test
    fun `a damaged certificate block between two certificates is refused`() {
        val contents =
            listOf(
                THIRD.replaceFirst("-----BEGIN", "----BEGIN").replaceFirst("-----END", "----END"),
                THIRD.replace("-----BEGIN CERTIFICATE-----", "-----begin certificate-----")
                    .replace("-----END CERTIFICATE-----", "-----end certificate-----"),
                THIRD.replace("BEGIN CERTIFICATE", "BEGIN Certificate")
                    .replace("END CERTIFICATE", "END Certificate"),
                THIRD.replace("CERTIFICATE", "TRUSTED CERTIFICATE"),
            )
        for (damaged in contents) {
            assertConfigError(
                "CA certificate: content after certificate 1 is not a certificate.",
                inputs = listOf(damaged),
            ) {
                parse(FIRST + damaged + SECOND)
            }
        }
    }

    @Test
    fun `reads indented blocks and blank lines`() {
        val content =
            "\n\n" +
                (FIRST + "\n\n" + SECOND).lines().joinToString("\n") { "    \t$it  " } +
                "\n\n  \n"
        assertEquals(listOf("CN=First CA", "CN=Second CA"), subjects(parse(content)))
    }

    @Test
    fun `reads content whose line breaks became spaces`() {
        val content = (FIRST + SECOND).trim().replace("\n", " ")
        assertEquals(listOf("CN=First CA", "CN=Second CA"), subjects(parse(content)))
    }

    @Test
    fun `skips comment text between two certificates`() {
        val content = "# First CA\n$FIRST\nSecond CA\n=========\n$SECOND\n"
        assertEquals(listOf("CN=First CA", "CN=Second CA"), subjects(parse(content)))
    }

    @Test
    fun `keeps a certificate that occurs twice once`() {
        val certificates = parse(FIRST + SECOND + FIRST + THIRD + SECOND)
        assertEquals(ALL_SUBJECTS, subjects(certificates))
    }

    @Test
    fun `reads the X509 CERTIFICATE label`() {
        val content = FIRST.replace("CERTIFICATE-----", "X509 CERTIFICATE-----")
        assertEquals(listOf("CN=First CA"), subjects(parse(content)))
    }

    @Test
    fun `returns the certificate that was pasted`() {
        assertEquals(PemTestSupport.der(FIRST).toList(), parse(FIRST).single().encoded.toList())
    }

    @ParameterizedTest
    @ValueSource(strings = ["", " ", "\n\n", "\t\r\n"])
    fun `blank content has no certificate`(content: String) {
        assertConfigError(NO_CERTIFICATE) { parse(content) }
    }

    @ParameterizedTest
    @ValueSource(
        strings =
            [
                "not-a-certificate-must-stay-private",
                "MIIBszCCAVmgAwIBAgIUQ2FuYXJ5Q2FuYXJ5Q2FuYXJ5",
                "-----BEGIN CERTIFICATE-----",
                "-----BEGIN PRIVATE KEY-----\nc2VjcmV0LXNlY3JldA==\n-----END PRIVATE KEY-----",
                "-----END CERTIFICATE-----",
            ],
    )
    fun `content without a certificate block has no certificate`(content: String) {
        val message =
            if (content == "-----BEGIN CERTIFICATE-----") CANNOT_READ_FIRST else NO_CERTIFICATE
        val inputs = listOf(content).filter { PemTestSupport.bodyLines(it).isNotEmpty() }
        assertConfigError(message, inputs) { parse(content) }
    }

    @ParameterizedTest
    @EnumSource(TrailingContent::class)
    fun `a first certificate that cannot be read is an error`(trailing: TrailingContent) {
        val notACertificate =
            "-----BEGIN CERTIFICATE-----\nbm90LWEtY2VydGlmaWNhdGU=\n-----END CERTIFICATE-----\n"
        val notBase64 = "-----BEGIN CERTIFICATE-----\n!!not*base64!!\n-----END CERTIFICATE-----\n"
        val truncated = FIRST.substringBefore("-----END")
        val cutInTheMiddle =
            FIRST.lines().filterIndexed { index, _ -> index != 2 }.joinToString("\n")
        val extraBytes =
            PemTestSupport.pem("CERTIFICATE", PemTestSupport.der(FIRST) + byteArrayOf(0))
        val twice =
            PemTestSupport.pem(
                "CERTIFICATE",
                PemTestSupport.der(FIRST) + PemTestSupport.der(SECOND),
            )
        // PEM text as the content of a block is not a certificate either.
        val nested = PemTestSupport.pem("CERTIFICATE", FIRST.toByteArray())
        for (content in
            listOf(
                notACertificate,
                notBase64,
                truncated,
                cutInTheMiddle,
                extraBytes,
                twice,
                nested,
            )) {
            assertConfigError(CANNOT_READ_FIRST, inputs = listOf(content)) {
                parse(content + SECOND, trailing)
            }
        }
    }

    @Test
    fun `text after the last certificate is refused`() {
        val content = FIRST + SECOND + "private-note-must-not-be-shown\n"
        assertConfigError(
            "CA certificate: content after certificate 2 is not a certificate.",
            inputs = listOf(content),
        ) {
            parse(content)
        }
    }

    @Test
    fun `another block after a certificate is refused`() {
        val key = PemTestSupport.pem("PRIVATE KEY", "a-private-key-must-stay-private".toByteArray())
        for ((content, number) in
            listOf(FIRST + key to 1, FIRST + SECOND + key to 2, FIRST + key + SECOND to 1)) {
            assertConfigError(
                "CA certificate: content after certificate $number is not a certificate.",
                inputs = listOf(content),
            ) {
                parse(content)
            }
        }
    }

    @Test
    fun `a marker line without its block is refused`() {
        // The second certificate lost the first dash of its first line.
        val damaged = SECOND.replaceFirst("-----BEGIN", "----BEGIN")
        assertConfigError(
            "CA certificate: content after certificate 1 is not a certificate.",
            inputs = listOf(damaged),
        ) {
            parse(FIRST + damaged)
        }
        assertConfigError(
            "CA certificate: content after certificate 1 is not a certificate.",
            inputs = listOf(damaged),
        ) {
            parse(FIRST + damaged + THIRD)
        }
    }

    @Test
    fun `a later certificate that cannot be read is refused with its number`() {
        val truncated = SECOND.substringBefore("-----END")
        val damaged = SECOND.lines().filterIndexed { index, _ -> index != 3 }.joinToString("\n")
        assertConfigError(
            "CA certificate: certificate 2 cannot be read.",
            inputs = listOf(truncated),
        ) {
            parse(FIRST + truncated)
        }
        assertConfigError(
            "CA certificate: certificate 3 cannot be read.",
            inputs = listOf(damaged),
        ) {
            parse(FIRST + THIRD + damaged + "\n" + FIRST)
        }
    }

    @Test
    fun `ignore and warn uses the certificates before other content`() {
        val key = PemTestSupport.pem("PRIVATE KEY", "a-private-key-must-stay-private".toByteArray())
        val truncated = THIRD.substringBefore("-----END")
        val cases =
            listOf(
                FIRST + "private-note-must-not-be-shown\n" to 1,
                FIRST + SECOND + "private-note-must-not-be-shown" to 2,
                FIRST + key to 1,
                // What follows other content is not used either.
                FIRST + key + SECOND to 1,
                FIRST + SECOND + truncated to 2,
                FIRST + SECOND.replaceFirst("-----BEGIN", "----BEGIN") + THIRD to 1,
            )
        for ((content, count) in cases) {
            val warnings = mutableListOf<String>()
            val certificates =
                PemCertificates.parse(content, SETTING, TrailingContent.IGNORE_AND_WARN) {
                    warnings += it
                }
            assertEquals(ALL_SUBJECTS.take(count), subjects(certificates))
            assertEquals(
                listOf(
                    "CA certificate: read $count certificate(s). The content after them is not " +
                        "a certificate and was not used.",
                ),
                warnings,
            )
            PemTestSupport.assertNothingShown(warnings.single(), listOf(content))
        }
    }

    @Test
    fun `ignore and warn skips other content that does not follow a certificate, and warns`() {
        val key = PemTestSupport.pem("PRIVATE KEY", "a-private-key-must-stay-private".toByteArray())
        val fourDashes =
            THIRD.replaceFirst("-----BEGIN", "----BEGIN").replaceFirst("-----END", "----END")
        val lowerCase =
            THIRD.replace("-----BEGIN CERTIFICATE-----", "-----begin certificate-----")
                .replace("-----END CERTIFICATE-----", "-----end certificate-----")
        val before = "Content before or between them"
        val everywhere = "Content before, between or after them"
        val cases =
            listOf(
                Triple(key + FIRST + SECOND, 2, before),
                Triple(THIRD.replaceFirst("-----BEGIN", "----BEGIN") + FIRST, 1, before),
                Triple(THIRD.replace("CERTIFICATE", "TRUSTED CERTIFICATE") + FIRST, 1, before),
                // A block whose marker lines the reader does not see as marker lines does not
                // end the result.
                Triple(FIRST + fourDashes + SECOND, 2, before),
                Triple(FIRST + lowerCase + SECOND, 2, before),
                Triple(key + FIRST + "private-note-must-not-be-shown\n", 1, everywhere),
                Triple(FIRST + lowerCase + SECOND + key + THIRD, 2, everywhere),
            )
        for ((content, count, where) in cases) {
            val warnings = mutableListOf<String>()
            val certificates =
                PemCertificates.parse(content, SETTING, TrailingContent.IGNORE_AND_WARN) {
                    warnings += it
                }
            assertEquals(ALL_SUBJECTS.take(count), subjects(certificates))
            assertEquals(
                listOf(
                    "CA certificate: read $count certificate(s). $where is not a certificate " +
                        "and was not used.",
                ),
                warnings,
            )
            PemTestSupport.assertNothingShown(warnings.single(), listOf(content))
        }
    }

    @Test
    fun `ignore and warn does not warn without other content`() {
        val warnings = mutableListOf<String>()
        val content = "comment\n$FIRST\ncomment\n$SECOND\n\n"
        val certificates =
            PemCertificates.parse(content, SETTING, TrailingContent.IGNORE_AND_WARN) {
                warnings += it
            }
        assertEquals(listOf("CN=First CA", "CN=Second CA"), subjects(certificates))
        assertEquals(emptyList<String>(), warnings)
    }

    @Test
    fun `ignore and warn logs and returns through the public function`() {
        val events: List<CapturedLog> =
            LogCapture().use { capture ->
                val certificates =
                    PemCertificates.parse(
                        FIRST + "trailing text",
                        SETTING,
                        TrailingContent.IGNORE_AND_WARN,
                    )
                assertEquals(listOf("CN=First CA"), subjects(certificates))
                capture.events
            }
        assertEquals(
            listOf(
                CapturedLog(
                    level = "WARN",
                    logger = "io.airbyte.cdk.security.pem.PemCertificates",
                    message =
                        "CA certificate: read 1 certificate(s). The content after them is not a " +
                            "certificate and was not used.",
                ),
            ),
            events,
        )
    }

    @Test
    fun `the message starts with the setting title`() {
        assertConfigError(
            "Server certificate (PEM): no certificate found. " +
                "Paste one or more PEM certificates (-----BEGIN CERTIFICATE-----).",
        ) {
            PemCertificates.parse("", "Server certificate (PEM)")
        }
    }

    private fun parse(
        content: String,
        trailing: TrailingContent = TrailingContent.REFUSE,
    ): List<X509Certificate> = PemCertificates.parse(content, SETTING, trailing)

    private fun subjects(certificates: List<X509Certificate>): List<String> = certificates.map {
        it.subjectX500Principal.name
    }

    companion object {
        private const val SETTING = "CA certificate"
        private const val NO_CERTIFICATE =
            "CA certificate: no certificate found. " +
                "Paste one or more PEM certificates (-----BEGIN CERTIFICATE-----)."
        private const val CANNOT_READ_FIRST = "CA certificate: certificate 1 cannot be read."
        private const val BEFORE_FIRST =
            "CA certificate: content before the first certificate is not a certificate. Paste " +
                "only PEM certificates, each with its -----BEGIN CERTIFICATE----- and " +
                "-----END CERTIFICATE----- line."
        private val ALL_SUBJECTS = listOf("CN=First CA", "CN=Second CA", "CN=Third CA")

        private val FIRST = TestCertificateAuthority("First CA").certificatePem
        private val SECOND = TestCertificateAuthority("Second CA").certificatePem
        private val THIRD = TestCertificateAuthority("Third CA").certificatePem
    }
}
