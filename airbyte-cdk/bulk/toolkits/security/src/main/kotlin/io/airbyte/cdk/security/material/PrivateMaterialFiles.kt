/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.cdk.security.material

import io.airbyte.cdk.SystemErrorException
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.FileAttribute
import java.nio.file.attribute.PosixFileAttributes
import java.nio.file.attribute.PosixFilePermission
import java.nio.file.attribute.PosixFilePermissions
import java.nio.file.attribute.UserPrincipal
import java.security.SecureRandom

/**
 * The private directory that holds the files a driver needs, and their life cycle.
 *
 * Some drivers take key and certificate material only as the path of a file. This class is where
 * the toolkit puts such files.
 *
 * Rules a caller must know:
 * - There is one directory per instance, under `java.io.tmpdir`. It is created on the first write
 *   with access for the owner only (mode 0700), and every file in it is created with mode 0600. On
 *   a file system without POSIX permissions, access is restricted to the owner as far as
 *   `java.io.File` can do it, and the write does not fail when it cannot.
 * - The name of a file is its kind, a random part and the suffix. It never depends on the content.
 * - The same input gives the same file again for the life of the directory, so building a
 *   configuration twice does not create two files.
 * - The directory and the files are created without following a symbolic link, and a path that
 *   exists already is never used. Before each later use the directory is looked at again, without
 *   following a link: when it is gone, a new one is created; when the path is no longer a directory
 *   of the same owner with access for the owner only, the write fails.
 * - [close] deletes the files and the directory. A JVM shutdown hook, registered when an instance
 *   first creates a directory, does the same when the JVM exits, and from then on the instance
 *   refuses to write. A process that is killed does not run the hook, and its files stay until the
 *   temporary directory is cleaned.
 * - A file that cannot be written is a [SystemErrorException], not a configuration error: the cause
 *   is in the file system of the process, not in a setting. Its message has no path; its cause,
 *   when the file system reported an error, is that `IOException`. A kind or suffix with other
 *   characters than the allowed ones is an `IllegalArgumentException`.
 * - All functions can be called from several threads.
 */
class PrivateMaterialFiles
internal constructor(
    /** The directory in which the private directory is created. */
    private val parent: () -> Path,
    /** Whether permissions are given at creation. Null: when the file system has them. */
    private val posixPermissions: Boolean?,
) : AutoCloseable {

    internal constructor() : this({ Path.of(System.getProperty("java.io.tmpdir")) }, null)

    companion object {
        /** The instance of this process. The directory is created on first use. */
        val process: PrivateMaterialFiles = PrivateMaterialFiles()

        private const val DIRECTORY_PREFIX = "airbyte-security-"
        private const val SHUTDOWN_HOOK_NAME = "airbyte-security-files-cleanup"
        private const val RANDOM_NAME_BYTES = 16
        private const val POSIX = "posix"
        private val NO_FOLLOW = LinkOption.NOFOLLOW_LINKS
        private val OTHERS: Set<PosixFilePermission> = PosixFilePermissions.fromString("---rwxrwx")
        private val KIND = Regex("[A-Za-z0-9_-]+")
        private val SUFFIX = Regex("[A-Za-z0-9._-]*")
        private val OWNER_ONLY_DIRECTORY: FileAttribute<Set<PosixFilePermission>> =
            PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------"))
        private val OWNER_ONLY_FILE: FileAttribute<Set<PosixFilePermission>> =
            PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------"))

        // One generator for the names, kept in a field and created on first use.
        private val random: SecureRandom by lazy { SecureRandom() }

        private fun randomName(): String =
            ByteArray(RANDOM_NAME_BYTES).also(random::nextBytes).joinToString("") {
                "%02x".format(it)
            }
    }

    private val lock = Any()

    // All of the following is read and written under the lock.
    private var directory: Path? = null
    private val files = mutableListOf<Path>()
    private val remembered = HashMap<String, Any>()
    private var shutdownHook: Thread? = null

    /** The owner of [directory] when it was created, where the file system has owners. */
    private var owner: UserPrincipal? = null

    /** True from the moment the shutdown hook runs: the JVM exits, and nothing is written. */
    private var shuttingDown = false

    /**
     * Writes [bytes] to an owner-only file. For a driver that needs a file with these exact bytes.
     * [kind] becomes the file name prefix and must be a constant, never user content.
     *
     * The bytes are written as they are, without a password to protect them. The functions of
     * [TrustMaterial] and [ClientIdentity] write a private key only inside a key store with a
     * generated password; a caller that writes one with this function owns that decision.
     *
     * The same [kind], [suffix] and [bytes] give the same file again.
     *
     * @param kind letters, digits, `-` and `_`.
     * @param suffix the end of the file name, with its dot, for example `.pem`. Can be empty.
     * @throws SystemErrorException when the file cannot be written. Its message names [kind] and
     *   has no path; its cause is the `IOException` of the file system, when there is one.
     * @throws IllegalArgumentException when [kind] or [suffix] has another character.
     */
    fun writePrivate(kind: String, suffix: String, bytes: ByteArray): Path {
        val key = MaterialSupport.digest("writePrivate/$kind", "", suffix, listOf(bytes))
        return reuse(key, { it }) { write(kind, suffix, bytes, kind) }
    }

    /** The files of this instance that exist now, for a caller that lists or checks them. */
    fun paths(): List<Path> =
        synchronized(lock) { files.filter { Files.isRegularFile(it, NO_FOLLOW) } }

    /**
     * Deletes every file and the directory. Safe to call twice. A later write starts a new
     * directory.
     */
    override fun close() {
        synchronized(lock) {
            files.forEach(::delete)
            files.clear()
            remembered.clear()
            directory?.let(::delete)
            directory = null
        }
    }

    /**
     * The value that [create] returned for [key] before, or else what it returns now. A value whose
     * file is gone is created again. [key] comes from [MaterialSupport.digest].
     */
    internal fun <T : Any> reuse(key: String, pathOf: (T) -> Path, create: () -> T): T =
        synchronized(lock) {
            @Suppress("UNCHECKED_CAST") val known = remembered[key] as T?
            if (
                known != null &&
                    !shuttingDown &&
                    intact(directory) &&
                    Files.isRegularFile(pathOf(known), NO_FOLLOW)
            ) {
                known
            } else {
                create().also { remembered[key] = it }
            }
        }

    /**
     * Writes a new owner-only file. [setting] is the name that the error message gives to the file:
     * the title of a setting, or the kind of [writePrivate].
     *
     * @throws SystemErrorException when the file cannot be written.
     */
    internal fun write(kind: String, suffix: String, bytes: ByteArray, setting: String): Path {
        require(KIND.matches(kind)) { "kind must consist of letters, digits, '-' and '_'" }
        require(SUFFIX.matches(suffix)) {
            "suffix must consist of letters, digits, '.', '-' and '_'"
        }
        synchronized(lock) {
            if (shuttingDown) {
                throw SystemErrorException(
                    "Cannot write a temporary file for $setting: the process is ending.",
                )
            }
            var file: Path? = null
            try {
                file =
                    createOwnerOnly(
                        usableDirectory(setting).resolve(kind + "-" + randomName() + suffix),
                    )
                files.add(file)
                Files.write(file, bytes, StandardOpenOption.WRITE, NO_FOLLOW)
                return file
            } catch (e: IOException) {
                file?.let {
                    delete(it)
                    files.remove(it)
                }
                // The exception names a path and never the bytes, so it is kept as the cause. The
                // message has no path.
                throw SystemErrorException("Cannot write a temporary file for $setting.", e)
            }
        }
    }

    /** The shutdown hook of this instance, once a directory was created. */
    internal fun shutdownHook(): Thread? = synchronized(lock) { shutdownHook }

    /**
     * The directory, created now on first use, after [close], or when it was removed.
     *
     * @throws SystemErrorException when the path of the directory is now something else.
     */
    private fun usableDirectory(setting: String): Path {
        directory?.let { known ->
            when (state(known)) {
                DirectoryState.INTACT -> return known
                DirectoryState.GONE -> Unit
                DirectoryState.REPLACED ->
                    throw SystemErrorException(
                        "Cannot write a temporary file for $setting: the private directory " +
                            "of this process was replaced or opened to other users.",
                    )
            }
        }
        files.clear()
        remembered.clear()
        directory = null
        val path = parent().toAbsolutePath().resolve(DIRECTORY_PREFIX + randomName())
        // Fails when the path exists, also as a symbolic link: nothing that is there is used.
        if (permissionsAtCreation(path)) {
            Files.createDirectory(path, OWNER_ONLY_DIRECTORY)
        } else {
            Files.createDirectory(path)
            restrictToOwner(path, isDirectory = true)
        }
        owner = ownerOf(path)
        directory = path
        registerShutdownHook()
        return path
    }

    private enum class DirectoryState {
        INTACT,
        GONE,
        REPLACED,
    }

    private fun intact(path: Path?): Boolean = path != null && state(path) == DirectoryState.INTACT

    /**
     * What is at the path of the private directory now, without following a symbolic link. INTACT:
     * a directory of the owner that created it, with no access for the group and for others where
     * the file system has permissions.
     */
    private fun state(path: Path): DirectoryState =
        try {
            if (path.fileSystem.supportedFileAttributeViews().contains(POSIX)) {
                val attributes =
                    Files.readAttributes(path, PosixFileAttributes::class.java, NO_FOLLOW)
                val ownerOnly = attributes.permissions().none { it in OTHERS }
                if (attributes.isDirectory && ownerOnly && attributes.owner() == owner) {
                    DirectoryState.INTACT
                } else {
                    DirectoryState.REPLACED
                }
            } else {
                val attributes =
                    Files.readAttributes(path, BasicFileAttributes::class.java, NO_FOLLOW)
                if (attributes.isDirectory && ownerOf(path) == owner) {
                    DirectoryState.INTACT
                } else {
                    DirectoryState.REPLACED
                }
            }
        } catch (_: NoSuchFileException) {
            DirectoryState.GONE
        } catch (_: IOException) {
            DirectoryState.REPLACED
        }

    /** Null on a file system without owners. */
    private fun ownerOf(path: Path): UserPrincipal? =
        try {
            Files.getOwner(path, NO_FOLLOW)
        } catch (_: UnsupportedOperationException) {
            null
        }

    private fun createOwnerOnly(path: Path): Path {
        if (permissionsAtCreation(path)) {
            // The permissions are part of the creation: the file never exists with others.
            Files.createFile(path, OWNER_ONLY_FILE)
        } else {
            // Created empty, restricted, and only then written.
            Files.createFile(path)
            restrictToOwner(path, isDirectory = false)
        }
        return path
    }

    private fun permissionsAtCreation(path: Path): Boolean =
        posixPermissions ?: path.fileSystem.supportedFileAttributeViews().contains(POSIX)

    /**
     * Without POSIX permissions: takes access from everyone, then gives it back to the owner. The
     * results are not checked, because a file system that cannot do this must not stop the write.
     */
    private fun restrictToOwner(path: Path, isDirectory: Boolean) {
        val file =
            try {
                path.toFile()
            } catch (_: UnsupportedOperationException) {
                // Not a file of the default file system: java.io.File cannot reach it.
                return
            }
        file.setReadable(false, false)
        file.setWritable(false, false)
        if (isDirectory) file.setExecutable(false, false)
        file.setReadable(true, true)
        file.setWritable(true, true)
        if (isDirectory) file.setExecutable(true, true)
    }

    private fun registerShutdownHook() {
        if (shutdownHook != null) return
        val hook =
            Thread(
                {
                    synchronized(lock) {
                        shuttingDown = true
                        close()
                    }
                },
                SHUTDOWN_HOOK_NAME,
            )
        try {
            Runtime.getRuntime().addShutdownHook(hook)
            shutdownHook = hook
        } catch (_: IllegalStateException) {
            // The JVM is shutting down already; there is nothing to register.
        }
    }

    private fun delete(path: Path) {
        try {
            Files.deleteIfExists(path)
        } catch (_: IOException) {
            // Best effort: the temporary directory is cleaned from outside.
        }
    }
}
