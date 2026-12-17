/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.cdk.security.pem

import io.airbyte.cdk.ConfigErrorException
import io.github.oshai.kotlinlogging.KotlinLogging
import java.io.ByteArrayInputStream
import java.security.cert.CertificateException
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate

private val log = KotlinLogging.logger {}

/** What happens to content after the last certificate that is not a certificate. */
enum class TrailingContent {
    /** The content is refused with a configuration error. */
    REFUSE,

    /**
     * The certificates before that content are used, the rest is not, and one warning is logged.
     * For a setting that has to keep accepting such values.
     */
    IGNORE_AND_WARN,
}

/**
 * Reads X.509 certificates from pasted PEM content.
 *
 * Rules a caller must know:
 * - Every certificate is returned, in the order of the content. A certificate that occurs more than
 *   once is returned once.
 * - Content before the first certificate is skipped. So are blank lines, the indentation of the
 *   lines, and comment text between two certificates.
 * - After the first certificate, anything else is content that is not a certificate: a PEM block of
 *   another kind, a marker line without its block, or text after the last certificate.
 *   [TrailingContent] decides what happens to it.
 * - A certificate block that cannot be decoded is an error. With [TrailingContent.IGNORE_AND_WARN],
 *   this holds for the first certificate only; a later one counts as content that is not a
 *   certificate.
 * - No message and no log line contains a part of the content.
 */
object PemCertificates {
    private const val X509 = "X.509"
    private const val DER_SEQUENCE: Byte = 0x30
    private val LABELS = setOf("CERTIFICATE", "X509 CERTIFICATE")

    /**
     * Every certificate in [pem], in order. Text before the first block, blank lines and
     * indentation of the block lines are skipped.
     *
     * @param setting the title of the setting, as the user sees it; used in messages.
     * @throws ConfigErrorException when there is no certificate, or per [trailing].
     */
    fun parse(
        pem: String,
        setting: String,
        trailing: TrailingContent = TrailingContent.REFUSE,
    ): List<X509Certificate> = parse(pem, setting, trailing) { message -> log.warn { message } }

    /** [parse] with the warning of [TrailingContent.IGNORE_AND_WARN] passed to [warn]. */
    internal fun parse(
        pem: String,
        setting: String,
        trailing: TrailingContent,
        warn: (String) -> Unit,
    ): List<X509Certificate> {
        val text = PemBlocks.scan(pem)
        val first = text.blocks.indexOfFirst { it.label in LABELS }
        if (first < 0) throw PemErrors.noCertificate(setting)

        val factory = CertificateFactory.getInstance(X509)
        val certificates = LinkedHashSet<X509Certificate>()
        var read = 0
        // Returns normally when the certificates read so far are the result.
        fun otherContent() {
            if (trailing == TrailingContent.REFUSE) {
                throw PemErrors.contentAfterCertificate(setting, read)
            }
            warn(
                "$setting: read $read certificate(s). The content after them is not a " +
                    "certificate and was not used.",
            )
        }
        for (block in text.blocks.drop(first)) {
            if (read > 0 && (block.label !in LABELS || PemBlocks.hasMarker(block.textBefore))) {
                otherContent()
                return certificates.toList()
            }
            val certificate = block.decode()?.let { decode(factory, it) }
            if (certificate == null) {
                if (read == 0 || trailing == TrailingContent.REFUSE) {
                    throw PemErrors.unreadableCertificate(setting, read + 1)
                }
                otherContent()
                return certificates.toList()
            }
            certificates += certificate
            read++
        }
        if (text.textAfter.isNotBlank()) otherContent()
        return certificates.toList()
    }

    /** The certificate that [der] is, or null. The parser's exception is dropped on purpose. */
    private fun decode(factory: CertificateFactory, der: ByteArray): X509Certificate? {
        if (der.isEmpty() || der[0] != DER_SEQUENCE) return null
        val input = ByteArrayInputStream(der)
        return try {
            (factory.generateCertificate(input) as? X509Certificate)?.takeIf {
                input.available() == 0
            }
        } catch (_: CertificateException) {
            null
        }
    }
}
