/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.cdk.security.pem

import io.airbyte.cdk.ConfigErrorException
import io.github.oshai.kotlinlogging.KotlinLogging
import java.io.ByteArrayInputStream
import java.security.cert.CertificateException
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate

private val log = KotlinLogging.logger {}

/** What happens to content of a certificate setting that is not a certificate. */
enum class TrailingContent {
    /** The content is refused with a configuration error. */
    REFUSE,

    /**
     * The certificates before content that follows a certificate are used, that content and
     * everything after it are not, and one warning is logged. For a setting that has to keep
     * accepting such values.
     */
    IGNORE_AND_WARN,
}

/**
 * Reads X.509 certificates from pasted PEM content.
 *
 * Rules a caller must know:
 * - A certificate is a block with the label `CERTIFICATE` or `X509 CERTIFICATE`. Every certificate
 *   is returned, in the order of the content. A certificate that occurs more than once is returned
 *   once.
 * - Text without a marker line is skipped before the first certificate and between two
 *   certificates: a comment, or the text form of a certificate that some tools write in front of
 *   its block. So are blank lines and the indentation of the lines.
 * - Everything else is content that is not a certificate: a PEM block with another label, such as a
 *   private key or `TRUSTED CERTIFICATE`; a `BEGIN` or `END` marker line that the reader cannot
 *   use, because it has a dash too few or too many or is not in upper case; and any text after the
 *   last certificate. [TrailingContent] decides what happens to it.
 * - With [TrailingContent.REFUSE], content that is not a certificate is an error wherever it
 *   stands: before the first certificate, between two certificates or after the last one.
 * - With [TrailingContent.IGNORE_AND_WARN], the result is the certificates up to the first block
 *   with another label, or the first marker line with five dashes and an upper-case `BEGIN` or
 *   `END`, that follows a certificate. Other content that is not a certificate is skipped. One
 *   warning says that content was not used.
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
     * Every certificate in [pem], in order.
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
        val refuse = trailing == TrailingContent.REFUSE

        val factory = CertificateFactory.getInstance(X509)
        val certificates = LinkedHashSet<X509Certificate>()
        var read = 0
        // Content that is not a certificate and does not end the result: it is skipped.
        var skipped = first > 0 || PemBlocks.hasMarkerLike(text.blocks[first].textBefore)
        if (skipped && refuse) throw PemErrors.contentBeforeCertificate(setting)

        // Called once, when the certificates read so far are the result.
        fun result(after: Boolean): List<X509Certificate> {
            if (after && refuse) throw PemErrors.contentAfterCertificate(setting, read)
            val where =
                when {
                    after && skipped -> "Content before, between or after them"
                    after -> "The content after them"
                    skipped -> "Content before or between them"
                    else -> return certificates.toList()
                }
            warn(
                "$setting: read $read certificate(s). $where is not a certificate and was not used.",
            )
            return certificates.toList()
        }
        for (block in text.blocks.drop(first)) {
            if (read > 0) {
                if (block.label !in LABELS || PemBlocks.hasMarker(block.textBefore)) {
                    return result(after = true)
                }
                if (PemBlocks.hasMarkerLike(block.textBefore)) {
                    if (refuse) throw PemErrors.contentAfterCertificate(setting, read)
                    skipped = true
                }
            }
            val certificate = block.decode()?.let { decode(factory, it) }
            if (certificate == null) {
                if (read == 0 || refuse) throw PemErrors.unreadableCertificate(setting, read + 1)
                return result(after = true)
            }
            certificates += certificate
            read++
        }
        return result(after = text.textAfter.isNotBlank())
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
