/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.cdk.security.conformance

import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.io.PrintStream
import java.nio.charset.Charset

/**
 * Collects what the JVM writes to `System.out` and `System.err` while a capture is open.
 *
 * The first capture puts a stream in front of each of the two that passes every byte on and gives a
 * copy to the captures that are open; the last capture to close puts the two streams back. The
 * streams are those of the whole JVM, so a capture also holds what other threads write. A class
 * that keeps its own reference to the earlier `System.out`, as a console appender of a logging
 * library can, writes past the capture.
 */
internal object StandardStreams {
    private val lock = Any()
    private val open = ArrayList<Capture>()
    private var installed: Installed? = null

    private class Installed(
        val out: PrintStream,
        val err: PrintStream,
        val teeOut: PrintStream,
        val teeErr: PrintStream,
    )

    /** Starts a capture. Close it to get the text. */
    fun capture(): Capture =
        synchronized(lock) {
            val capture = Capture()
            if (installed == null) {
                val out: PrintStream = System.out
                val err: PrintStream = System.err
                val now =
                    Installed(out, err, PrintStream(Tee(out), true), PrintStream(Tee(err), true))
                System.setOut(now.teeOut)
                System.setErr(now.teeErr)
                installed = now
            }
            open += capture
            capture
        }

    /** What was written while it was open. */
    class Capture internal constructor() : AutoCloseable {
        internal val bytes = ByteArrayOutputStream()
        private var text: String? = null

        /** Stops collecting and puts the streams of the JVM back when no other capture is open. */
        override fun close() {
            end()
        }

        /** Closes the capture and returns the text. Safe to call again. */
        fun end(): String =
            synchronized(lock) {
                text?.let {
                    return it
                }
                open.remove(this)
                if (open.isEmpty()) restore()
                bytes.toString(Charset.defaultCharset()).also { text = it }
            }
    }

    /**
     * Called with [lock] held. It must not call a function of the two streams that this object put
     * in front: a thread that prints holds the lock of such a stream while it waits for [lock] in
     * [Tee], so a call that takes the lock of the stream here would wait for that thread forever.
     * These streams keep no bytes between two calls, so there is nothing of them to flush; the
     * earlier streams are flushed directly.
     */
    private fun restore() {
        val now: Installed = installed ?: return
        now.out.flush()
        now.err.flush()
        // A stream that another class installed in the meantime is left as it is.
        if (System.out === now.teeOut) System.setOut(now.out)
        if (System.err === now.teeErr) System.setErr(now.err)
        installed = null
    }

    /** Passes every byte to [target] and copies it to the captures that are open. */
    private class Tee(private val target: OutputStream) : OutputStream() {
        override fun write(b: Int) {
            synchronized(lock) {
                target.write(b)
                open.forEach { it.bytes.write(b) }
            }
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            synchronized(lock) {
                target.write(b, off, len)
                open.forEach { it.bytes.write(b, off, len) }
            }
        }

        override fun flush() {
            target.flush()
        }
    }
}
