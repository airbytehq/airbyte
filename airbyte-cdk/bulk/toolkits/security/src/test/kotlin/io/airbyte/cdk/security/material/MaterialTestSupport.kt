/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.cdk.security.material

import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import java.security.KeyStore
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.util.concurrent.Callable
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue

/** What the tests of this package share. Everything here uses the plain JDK, as a driver would. */
object MaterialTestSupport {
    private const val TIMEOUT_SECONDS = 60L

    /** A [PrivateMaterialFiles] under [parent], closed by [dispose]. */
    fun files(parent: Path, posixPermissions: Boolean? = null): PrivateMaterialFiles =
        PrivateMaterialFiles({ parent }, posixPermissions)

    /** Closes [files] and takes its shutdown hook out of the JVM again. */
    fun dispose(files: PrivateMaterialFiles) {
        files.close()
        files.shutdownHook()?.let { Runtime.getRuntime().removeShutdownHook(it) }
    }

    /** Opens a written key store the way a driver does: type, path and password. */
    fun open(file: KeyStoreFile): KeyStore =
        Files.newInputStream(file.path).use { input ->
            KeyStore.getInstance(file.type).apply {
                load(input, file.password.reveal().toCharArray())
            }
        }

    fun readCertificates(pemFile: Path): List<X509Certificate> =
        Files.newInputStream(pemFile).use { input ->
            CertificateFactory.getInstance("X.509").generateCertificates(input).map {
                it as X509Certificate
            }
        }

    fun subjects(certificates: List<X509Certificate>): List<String> = certificates.map {
        it.subjectX500Principal.name
    }

    fun assumePosix() {
        assumeTrue(
            FileSystems.getDefault().supportedFileAttributeViews().contains("posix"),
            "the default file system has no POSIX permissions",
        )
    }

    /** Fails unless [file] is a 0600 file in a 0700 directory. */
    fun assertOwnerOnly(file: Path) {
        assertTrue(Files.isRegularFile(file), "the file exists")
        assertEquals(
            "rw-------",
            PosixFilePermissions.toString(Files.getPosixFilePermissions(file)),
        )
        assertEquals(
            "rwx------",
            PosixFilePermissions.toString(Files.getPosixFilePermissions(file.parent)),
        )
    }

    /** Runs [task] on [threads] threads that start together, and returns what each returned. */
    fun <T> together(threads: Int, task: (Int) -> T): List<T> {
        val barrier = CyclicBarrier(threads)
        val executor = Executors.newFixedThreadPool(threads)
        try {
            val futures =
                (0 until threads).map { index ->
                    executor.submit(
                        Callable {
                            barrier.await(TIMEOUT_SECONDS, TimeUnit.SECONDS)
                            task(index)
                        },
                    )
                }
            return futures.map { it.get(TIMEOUT_SECONDS, TimeUnit.SECONDS) }
        } finally {
            executor.shutdownNow()
        }
    }
}
