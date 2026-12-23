/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.cdk.security.material

import io.airbyte.cdk.ConfigErrorException
import io.airbyte.cdk.SystemErrorException
import io.airbyte.cdk.security.conformance.TlsConformanceTest
import io.airbyte.cdk.security.pem.PemTestSupport.assertSystemError
import java.io.File
import java.io.IOException
import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.io.path.listDirectoryEntries
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assertions.fail
import org.junit.jupiter.api.Assumptions.assumeFalse
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.api.parallel.Isolated
import org.junit.jupiter.api.parallel.ResourceLock

/**
 * One test of this class writes to `PrivateMaterialFiles.process` and closes it. That object
 * belongs to the whole JVM, so no other test class runs at the same time.
 */
@Isolated
class PrivateMaterialFilesTest {
    @TempDir lateinit var parent: Path
    private val created = mutableListOf<PrivateMaterialFiles>()

    private fun files(
        parent: Path = this.parent,
        posixPermissions: Boolean? = null,
    ): PrivateMaterialFiles =
        MaterialTestSupport.files(parent, posixPermissions).also { created += it }

    @AfterEach
    fun removeFiles() {
        created.forEach(MaterialTestSupport::dispose)
    }

    @Test
    fun `nothing is created before the first write`() {
        val files = files()
        assertEquals(emptyList<Path>(), files.paths())
        assertEquals(emptyList<Path>(), parent.listDirectoryEntries())
        assertNull(files.shutdownHook())
        files.close()
        assertEquals(emptyList<Path>(), parent.listDirectoryEntries())
    }

    @Test
    fun `the directory and the files are for the owner only`() {
        MaterialTestSupport.assumePosix()
        val files = files()
        val first = files.writePrivate("first-kind", ".pem", CONTENT)
        val second = files.writePrivate("second_kind", "", CONTENT)

        MaterialTestSupport.assertOwnerOnly(first)
        MaterialTestSupport.assertOwnerOnly(second)
        assertEquals(first.parent, second.parent)
        assertEquals(parent, first.parent.parent)
        assertTrue(first.parent.fileName.toString().startsWith("airbyte-security-"))
        assertEquals(listOf(first.parent), parent.listDirectoryEntries())
    }

    @Test
    fun `without permissions at creation, access is restricted before the content is written`() {
        MaterialTestSupport.assumePosix()
        val files = files(posixPermissions = false)
        val file = files.writePrivate("fallback", ".bin", CONTENT)

        MaterialTestSupport.assertOwnerOnly(file)
        assertArrayEquals(CONTENT, Files.readAllBytes(file))
        files.close()
        assertEquals(emptyList<Path>(), parent.listDirectoryEntries())
    }

    @Test
    fun `a file system without POSIX permissions does not stop the write`() {
        val archive = parent.resolve("other-file-system.zip")
        FileSystems.newFileSystem(archive, mapOf("create" to "true")).use { zip ->
            assertFalse(zip.supportedFileAttributeViews().contains("posix"))
            val root = zip.getPath("/")
            val files = files(root)
            val file = files.writePrivate("material", ".bin", CONTENT)

            assertArrayEquals(CONTENT, Files.readAllBytes(file))
            assertSame(file, files.writePrivate("material", ".bin", CONTENT))
            assertEquals(listOf(file), files.paths())
            files.close()
            assertFalse(Files.exists(file))
            assertEquals(emptyList<Path>(), root.listDirectoryEntries())
        }
    }

    @Test
    fun `the file name is the kind, a random part and the suffix`() {
        val files = files()
        val content = "content-that-is-not-in-the-name".toByteArray()
        val file = files.writePrivate("client-key", ".pk8", content)
        val name = file.fileName.toString()

        assertTrue(Regex("client-key-[0-9a-f]{32}\\.pk8").matches(name), name)
        assertTrue(file.isAbsolute)
        assertArrayEquals(content, Files.readAllBytes(file))
        // Another set of files gives the same content another name.
        val other = files().writePrivate("client-key", ".pk8", content)
        assertNotEquals(name, other.fileName.toString())
        assertNotEquals(file.parent, other.parent)
    }

    @Test
    fun `the same input gives the same file`() {
        val files = files()
        val file = files.writePrivate("kind", ".bin", CONTENT)

        assertEquals(file, files.writePrivate("kind", ".bin", CONTENT.copyOf()))
        assertEquals(listOf(file), files.paths())
        val others =
            listOf(
                files.writePrivate("other-kind", ".bin", CONTENT),
                files.writePrivate("kind", ".der", CONTENT),
                files.writePrivate("kind", ".bin", CONTENT + 1),
                files.writePrivate("kind", ".bin", ByteArray(0)),
            )
        // A Path is a list of its names too, so it is added as a list of one.
        val all = others + listOf(file)
        assertEquals(5, all.toSet().size)
        assertEquals(all.toSet(), files.paths().toSet())
        assertEquals(0, Files.size(others.last()))
    }

    @Test
    fun `close removes the files and the directory, and can be called again`() {
        val files = files()
        val first = files.writePrivate("kind", ".bin", CONTENT)
        val second = files.writePrivate("kind", ".txt", CONTENT)
        assertEquals(setOf(first, second), files.paths().toSet())

        files.close()
        assertFalse(Files.exists(first))
        assertFalse(Files.exists(second))
        assertFalse(Files.exists(first.parent))
        assertEquals(emptyList<Path>(), files.paths())
        assertEquals(emptyList<Path>(), parent.listDirectoryEntries())
        files.close()
        files.close()
    }

    @Test
    fun `a write after close starts a new directory`() {
        val files = files()
        val before = files.writePrivate("kind", ".bin", CONTENT)
        files.close()
        val after = files.writePrivate("kind", ".bin", CONTENT)

        assertNotEquals(before.parent, after.parent)
        assertFalse(Files.exists(before))
        assertArrayEquals(CONTENT, Files.readAllBytes(after))
        assertEquals(listOf(after), files.paths())
        assertEquals(listOf(after.parent), parent.listDirectoryEntries())
    }

    @Test
    fun `a file that was removed is written again`() {
        val files = files()
        val first = files.writePrivate("kind", ".bin", CONTENT)
        Files.delete(first)
        assertEquals(emptyList<Path>(), files.paths())

        val second = files.writePrivate("kind", ".bin", CONTENT)
        assertArrayEquals(CONTENT, Files.readAllBytes(second))
        assertEquals(listOf(second), files.paths())
    }

    @Test
    fun `a directory that was removed is created again`() {
        val files = files()
        val first = files.writePrivate("kind", ".bin", CONTENT)
        Files.delete(first)
        Files.delete(first.parent)

        val second = files.writePrivate("other", ".bin", CONTENT)
        assertArrayEquals(CONTENT, Files.readAllBytes(second))
        assertEquals(listOf(second), files.paths())
        files.close()
        assertEquals(emptyList<Path>(), parent.listDirectoryEntries())
    }

    @Test
    fun `the kind and the suffix cannot leave the directory`() {
        val files = files()
        for (kind in listOf("", "../kind", "a/b", "a b", "kind.", "k\u0000")) {
            assertThrows<IllegalArgumentException> { files.writePrivate(kind, ".bin", CONTENT) }
        }
        for (suffix in listOf("/x", "/../x", ".a/b", " .bin", "\\x")) {
            assertThrows<IllegalArgumentException> { files.writePrivate("kind", suffix, CONTENT) }
        }
        assertEquals(emptyList<Path>(), parent.listDirectoryEntries())
    }

    @Test
    fun `a file that cannot be written is a system error with the path in its cause only`() {
        val files = files(parent.resolve("missing").resolve("directory"))
        val error =
            assertSystemError(
                "Cannot write a temporary file for some-kind.",
                cause = IOException::class.java,
            ) {
                files.writePrivate("some-kind", ".bin", CONTENT)
            }
        assertFalse(error.message!!.contains(parent.toString()))
        // The cause is the error of the file system; it says which path could not be written.
        assertTrue(error.cause!!.message!!.contains(parent.toString()), "${error.cause}")
        assertEquals(emptyList<Path>(), files.paths())
    }

    @Test
    fun `a failed write leaves no file behind`() {
        MaterialTestSupport.assumePosix()
        val files = files()
        val first = files.writePrivate("kind", ".bin", CONTENT)
        // The directory no longer takes new files.
        Files.setPosixFilePermissions(first.parent, PosixFilePermissions.fromString("r-x------"))
        try {
            // A user that the permissions do not bind, such as root, cannot run this case.
            assumeFalse(Files.isWritable(first.parent))
            val error =
                assertThrows<SystemErrorException> { files.writePrivate("other", ".bin", CONTENT) }
            assertTrue(error.cause is IOException, "${error.cause}")
            assertEquals(listOf(first), files.paths())
        } finally {
            Files.setPosixFilePermissions(
                first.parent,
                PosixFilePermissions.fromString("rwx------"),
            )
        }
        assertNotNull(files.writePrivate("other", ".bin", CONTENT))
    }

    @Test
    fun `a symbolic link at the path of the directory is not followed`() {
        val elsewhere = Files.createDirectory(parent.resolve("elsewhere"))
        val files = files()
        val first = files.writePrivate("kind", ".bin", CONTENT)
        val directory = first.parent
        Files.delete(first)
        Files.delete(directory)
        try {
            Files.createSymbolicLink(directory, elsewhere)
        } catch (e: Exception) {
            assumeFalse(true, "this file system has no symbolic links: $e")
        }

        for (attempt in 1..2) {
            assertSystemError(
                "Cannot write a temporary file for kind: the private directory of this " +
                    "process was replaced or opened to other users.",
            ) {
                files.writePrivate("kind", ".bin", CONTENT)
            }
        }
        assertEquals(emptyList<Path>(), elsewhere.listDirectoryEntries())
        assertEquals(emptyList<Path>(), files.paths())

        // Once the link is gone, the instance starts a new directory.
        Files.delete(directory)
        val second = files.writePrivate("kind", ".bin", CONTENT)
        assertNotEquals(directory, second.parent)
        assertTrue(Files.isDirectory(second.parent, LinkOption.NOFOLLOW_LINKS))
    }

    @Test
    fun `a directory that was opened to other users is not used again`() {
        MaterialTestSupport.assumePosix()
        val files = files()
        val first = files.writePrivate("kind", ".bin", CONTENT)
        Files.setPosixFilePermissions(first.parent, PosixFilePermissions.fromString("rwxr-x---"))

        // Not for a new file, and not for the file that was written before.
        for (kind in listOf("other", "kind")) {
            assertSystemError(
                "Cannot write a temporary file for $kind: the private directory of this " +
                    "process was replaced or opened to other users.",
            ) {
                files.writePrivate(kind, ".bin", CONTENT)
            }
        }
        assertEquals(listOf(first), first.parent.listDirectoryEntries())

        Files.setPosixFilePermissions(first.parent, PosixFilePermissions.fromString("rwx------"))
        assertEquals(first, files.writePrivate("kind", ".bin", CONTENT))
    }

    @Test
    fun `a file that was replaced by a symbolic link is written again`() {
        val elsewhere = Files.write(parent.resolve("elsewhere.bin"), byteArrayOf(9))
        val files = files()
        val first = files.writePrivate("kind", ".bin", CONTENT)
        Files.delete(first)
        try {
            Files.createSymbolicLink(first, elsewhere)
        } catch (e: Exception) {
            assumeFalse(true, "this file system has no symbolic links: $e")
        }

        val second = files.writePrivate("kind", ".bin", CONTENT)
        assertNotEquals(first, second)
        assertArrayEquals(CONTENT, Files.readAllBytes(second))
        assertArrayEquals(byteArrayOf(9), Files.readAllBytes(elsewhere))
        assertEquals(listOf(second), files.paths())
        Files.delete(first)
    }

    @Test
    fun `after the shutdown hook ran, nothing is written`() {
        val files = files()
        val first = files.writePrivate("kind", ".bin", CONTENT)
        val hook = files.shutdownHook()!!
        // What the JVM does at exit, while another thread still builds a configuration.
        hook.run()
        assertTrue(Runtime.getRuntime().removeShutdownHook(hook))

        for (kind in listOf("kind", "other")) {
            assertSystemError(
                "Cannot write a temporary file for $kind: the process is ending.",
            ) {
                files.writePrivate(kind, ".bin", CONTENT)
            }
        }
        assertFalse(Files.exists(first))
        assertEquals(emptyList<Path>(), files.paths())
        assertEquals(emptyList<Path>(), parent.listDirectoryEntries())
        assertSame(hook, files.shutdownHook())
    }

    @Test
    fun `one shutdown hook removes the files`() {
        val files = files()
        val first = files.writePrivate("kind", ".bin", CONTENT)
        val hook = files.shutdownHook()
        assertNotNull(hook)
        assertEquals("airbyte-security-files-cleanup", hook!!.name)

        // The same hook stays for the next directory.
        files.close()
        val second = files.writePrivate("kind", ".bin", CONTENT)
        assertSame(hook, files.shutdownHook())

        // What the JVM does at exit.
        hook.run()
        assertFalse(Files.exists(first))
        assertFalse(Files.exists(second))
        assertEquals(emptyList<Path>(), parent.listDirectoryEntries())
        // It was registered with the JVM: only a registered hook can be removed.
        assertTrue(Runtime.getRuntime().removeShutdownHook(hook))
    }

    @Test
    fun `the files of the process are removed when the JVM exits`(@TempDir outputDirectory: Path) {
        val classPath =
            listOf(
                    PrivateMaterialFiles::class.java,
                    ShutdownHookProbe::class.java,
                    ConfigErrorException::class.java,
                    Unit::class.java,
                )
                .map { Path.of(it.protectionDomain.codeSource.location.toURI()).toString() }
                .distinct()
                .joinToString(File.pathSeparator)
        val java = Path.of(System.getProperty("java.home"), "bin", "java").toString()
        val outputFile: Path = outputDirectory.resolve("second-jvm.txt")
        val process =
            ProcessBuilder(
                    java,
                    "-cp",
                    classPath,
                    "-Djava.io.tmpdir=$parent",
                    ShutdownHookProbe::class.java.name,
                )
                .redirectErrorStream(true)
                // To a file: a second JVM that hangs must not block this test in a read.
                .redirectOutput(outputFile.toFile())
                .start()
        if (!process.waitFor(2, TimeUnit.MINUTES)) {
            process.destroyForcibly()
            fail<Nothing>("the second JVM did not end:\n${Files.readString(outputFile)}")
        }
        val output = Files.readString(outputFile)
        assertEquals(0, process.exitValue(), output)

        val written = output.lines().filter { it.startsWith("FILE ") }.map { it.substring(5) }
        assertEquals(2, written.size, output)
        assertTrue(output.lines().contains("EXISTED true"), output)
        for (file in written.map(Path::of)) {
            assertEquals(parent.toRealPath(), file.parent.parent.toRealPath())
            assertFalse(Files.exists(file), "the file is still there")
            assertFalse(Files.exists(file.parent), "the directory is still there")
        }
        assertEquals(emptyList<Path>(), parent.listDirectoryEntries())
    }

    @Test
    @ResourceLock(TlsConformanceTest.PRIVATE_FILES_LOCK)
    fun `the instance of the process uses the temporary directory of the JVM`() {
        val files = PrivateMaterialFiles.process
        assertSame(files, PrivateMaterialFiles.process)
        try {
            val file = files.writePrivate("process-test", ".bin", CONTENT)
            val temporary = Path.of(System.getProperty("java.io.tmpdir")).toRealPath()
            assertEquals(temporary, file.parent.parent.toRealPath())
            assertTrue(file.parent.fileName.toString().startsWith("airbyte-security-"))
            assertTrue(file in files.paths())
        } finally {
            files.close()
        }
    }

    @Test
    fun `several threads that write the same input get one file`() {
        val files = files()
        val paths = MaterialTestSupport.together(16) { files.writePrivate("kind", ".bin", CONTENT) }
        assertEquals(1, paths.toSet().size)
        assertEquals(paths.take(1), files.paths())
        assertEquals(1, parent.listDirectoryEntries().size)
    }

    @Test
    fun `several threads that write other inputs get a file each in one directory`() {
        val files = files()
        val paths =
            MaterialTestSupport.together(16) { thread ->
                (0 until 20).map {
                    files.writePrivate("kind", ".bin", byteArrayOf(thread.toByte(), it.toByte()))
                }
            }
        val all = paths.flatten()
        assertEquals(320, all.toSet().size)
        assertEquals(1, all.map { it.parent }.toSet().size)
        assertEquals(all.toSet(), files.paths().toSet())
        for (thread in 0 until 16) {
            assertArrayEquals(byteArrayOf(thread.toByte(), 7), Files.readAllBytes(paths[thread][7]))
        }
    }

    @Test
    fun `writes and close from several threads leave nothing behind`() {
        val files = files()
        val failed = AtomicBoolean(false)
        MaterialTestSupport.together(12) { thread ->
            try {
                repeat(100) { round ->
                    if (thread % 4 == 0) {
                        files.close()
                    } else {
                        val content = byteArrayOf(thread.toByte(), round.toByte())
                        // The file can be gone at once, but a write never fails.
                        files.writePrivate("kind", ".bin", content)
                        files.paths()
                    }
                }
            } catch (e: Exception) {
                failed.set(true)
                throw e
            }
        }
        assertFalse(failed.get())
        files.close()
        assertEquals(emptyList<Path>(), files.paths())
        assertEquals(emptyList<Path>(), parent.listDirectoryEntries())
    }

    companion object {
        private val CONTENT = "bytes for a driver".toByteArray()
    }
}

/** What the second JVM of the shutdown test runs: it writes two files and ends normally. */
object ShutdownHookProbe {
    @JvmStatic
    fun main(args: Array<String>) {
        val files = PrivateMaterialFiles.process
        val first = files.writePrivate("first", ".bin", byteArrayOf(1))
        val second = files.writePrivate("second", ".bin", byteArrayOf(2))
        println("FILE $first")
        println("FILE $second")
        println("EXISTED ${Files.exists(first) && Files.exists(second)}")
    }
}
