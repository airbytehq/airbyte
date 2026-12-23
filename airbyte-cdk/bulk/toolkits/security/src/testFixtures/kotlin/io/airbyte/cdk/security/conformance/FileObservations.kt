/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.cdk.security.conformance

import io.airbyte.cdk.security.material.PrivateMaterialFiles
import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.PosixFilePermission
import java.nio.file.attribute.PosixFilePermissions

/**
 * Finds the files that appear below a directory after the watch was created.
 *
 * With [withoutBuildTool], the directory `build` at the top and every directory whose name starts
 * with a dot belong to the build tool and are left out. A file that existed when the watch was
 * created is never reported, also when it changes. A file that is created and removed again between
 * two calls of [changes] is not seen.
 */
internal class DirectoryWatch(
    private val root: Path,
    /** How a finding names the directory. */
    val name: String,
    private val withoutBuildTool: Boolean,
) {
    private data class Stamp(val modified: Long, val size: Long)

    private val initial: Set<Path> = scan().keys
    private var reported: Map<Path, Stamp> = emptyMap()

    /**
     * The files that were created, or written again, since the last call: paths relative to the
     * directory, sorted.
     */
    fun changes(): List<String> {
        val created: Map<Path, Stamp> = scan().filterKeys { it !in initial }
        val changed: List<String> =
            created.filter { (path, stamp) -> reported[path] != stamp }.keys.map { it.toString() }
        reported = created
        return changed.sorted()
    }

    private fun scan(): Map<Path, Stamp> {
        val found = HashMap<Path, Stamp>()
        if (!Files.isDirectory(root)) return found
        Files.walkFileTree(
            root,
            object : SimpleFileVisitor<Path>() {
                override fun preVisitDirectory(
                    dir: Path,
                    attrs: BasicFileAttributes,
                ): FileVisitResult {
                    if (dir == root) return FileVisitResult.CONTINUE
                    val name: String = dir.fileName.toString()
                    val ownedByBuildTool: Boolean =
                        withoutBuildTool &&
                            (name.startsWith(".") ||
                                (dir.parent == root && name == BUILD_DIRECTORY))
                    return if (ownedByBuildTool) {
                        FileVisitResult.SKIP_SUBTREE
                    } else {
                        FileVisitResult.CONTINUE
                    }
                }

                override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                    found[root.relativize(file)] =
                        Stamp(attrs.lastModifiedTime().toMillis(), attrs.size())
                    return FileVisitResult.CONTINUE
                }

                // A file that goes away during the walk is not a finding.
                override fun visitFileFailed(file: Path, exc: IOException): FileVisitResult =
                    FileVisitResult.CONTINUE
            },
        )
        return found
    }

    private companion object {
        const val BUILD_DIRECTORY = "build"
    }
}

/** Checks the files of `PrivateMaterialFiles.process` the way the end of a process leaves them. */
internal object PrivateFilesCheck {
    private val OWNER_ONLY_FILE: Set<PosixFilePermission> =
        PosixFilePermissions.fromString("rw-------")
    private val OWNER_ONLY_DIRECTORY: Set<PosixFilePermission> =
        PosixFilePermissions.fromString("rwx------")

    /**
     * Checks that each file of [files] is a 0600 file in a 0700 directory, closes [files], and
     * checks that the files and their directories are gone. Returns one line for each finding. The
     * lines name files and never show content.
     */
    fun closeAndCheck(files: PrivateMaterialFiles = PrivateMaterialFiles.process): List<String> {
        val findings = mutableListOf<String>()
        val paths: List<Path> = files.paths()
        for (path in paths) {
            permissions(path)?.let {
                if (it != OWNER_ONLY_FILE) {
                    findings +=
                        "the private file ${name(path)} has the permissions " +
                            "${PosixFilePermissions.toString(it)}, not rw-------"
                }
            }
            permissions(path.parent)?.let {
                if (it != OWNER_ONLY_DIRECTORY) {
                    findings +=
                        "the directory of the private file ${name(path)} has the permissions " +
                            "${PosixFilePermissions.toString(it)}, not rwx------"
                }
            }
        }
        files.close()
        for (path in paths) {
            if (Files.exists(path)) {
                findings += "the private file ${name(path)} exists after close()"
            }
        }
        for (directory in paths.map { it.parent }.distinct()) {
            if (Files.exists(directory)) {
                findings += "the directory of the private files exists after close()"
            }
        }
        return findings
    }

    /** The file name with `*` for its random part, so that a finding reads the same each time. */
    private fun name(path: Path): String = path.fileName.toString().replace(RANDOM_PART, "-*")

    private val RANDOM_PART = Regex("-[0-9a-f]{16,}")

    /** Null on a file system without POSIX permissions, or when the file is gone. */
    private fun permissions(path: Path): Set<PosixFilePermission>? =
        try {
            Files.getPosixFilePermissions(path)
        } catch (_: UnsupportedOperationException) {
            null
        } catch (_: IOException) {
            null
        }
}
