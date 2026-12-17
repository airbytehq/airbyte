/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.cdk.security.conformance

import io.airbyte.cdk.security.ModuleFiles
import java.nio.channels.FileChannel
import java.nio.channels.FileLock
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.util.concurrent.Semaphore

/**
 * Lets one SQL Server container of the tests of this module run at a time. A SQL Server needs about
 * 2 GB of memory, and Gradle runs the test classes in several JVMs: the slot is a lock on a file in
 * the build directory, which all of them see, and a semaphore for the threads of one JVM.
 */
internal object SqlServerSlot {
    private val inThisJvm = Semaphore(1)

    /** Waits for the slot. Close the result to give it back. */
    fun acquire(): AutoCloseable {
        inThisJvm.acquire()
        try {
            val file: Path = ModuleFiles.moduleDirectory.resolve("build/tmp/sql-server-slot.lock")
            Files.createDirectories(file.parent)
            val channel: FileChannel =
                FileChannel.open(file, StandardOpenOption.CREATE, StandardOpenOption.WRITE)
            val lock: FileLock = channel.lock()
            return AutoCloseable {
                lock.release()
                channel.close()
                inThisJvm.release()
            }
        } catch (e: Exception) {
            inThisJvm.release()
            throw e
        }
    }
}
