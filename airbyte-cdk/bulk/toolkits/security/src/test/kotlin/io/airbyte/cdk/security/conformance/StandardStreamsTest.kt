/* Copyright (c) 2026 Airbyte, Inc., all rights reserved. */
package io.airbyte.cdk.security.conformance

import java.io.OutputStream
import java.io.PrintStream
import java.time.Duration
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTimeoutPreemptively
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.parallel.Isolated

/**
 * The capture of the standard streams. The streams belong to the whole JVM, and the tests replace
 * them for their duration, so no other test class runs at the same time.
 */
@Isolated
class StandardStreamsTest {
    private lateinit var earlierOut: PrintStream
    private lateinit var earlierErr: PrintStream
    private lateinit var out: PrintStream
    private lateinit var err: PrintStream

    /** The tests print a lot. None of it goes to the report of the build. */
    @BeforeEach
    fun replaceTheStreams() {
        earlierOut = System.out
        earlierErr = System.err
        out = PrintStream(OutputStream.nullOutputStream(), true)
        err = PrintStream(OutputStream.nullOutputStream(), true)
        System.setOut(out)
        System.setErr(err)
    }

    @AfterEach
    fun putTheStreamsBack() {
        System.setOut(earlierOut)
        System.setErr(earlierErr)
    }

    @Test
    fun `a capture holds what both streams got while it was open, and puts the streams back`() {
        System.out.println("before")
        val capture = StandardStreams.capture()
        System.out.println("to out")
        System.err.print("to err")
        val text: String = capture.end()
        System.out.println("after")

        assertTrue("to out" in text, text)
        assertTrue("to err" in text, text)
        assertFalse("before" in text, text)
        assertFalse("after" in text, text)
        assertSame(out, System.out)
        assertSame(err, System.err)
        // Safe to call again.
        assertSame(text, capture.end())
    }

    @Test
    fun `the streams are put back when the last of two captures ends`() {
        val first = StandardStreams.capture()
        val second = StandardStreams.capture()
        System.out.println("both")
        val firstText: String = first.end()
        System.out.println("second only")
        val secondText: String = second.end()

        assertTrue("both" in firstText && "second only" !in firstText, firstText)
        assertTrue("both" in secondText && "second only" in secondText, secondText)
        assertSame(out, System.out)
        assertSame(err, System.err)
    }

    /**
     * A thread that prints holds the lock of the stream it prints to while it hands the bytes to
     * the capture. The end of a capture must not wait for that lock while it holds the one of the
     * capture: the two threads would then wait for each other, and the suite would never end.
     */
    @Test
    fun `a capture ends while other threads print`() {
        val stop = AtomicBoolean(false)
        val writers: List<Thread> =
            listOf<() -> PrintStream>({ System.out }, { System.err }, { System.out }).map { stream
                ->
                thread(isDaemon = true, name = "standard-streams-test-writer") {
                    while (!stop.get()) {
                        stream().println("a line of another thread")
                        stream().print('x')
                        stream().flush()
                    }
                }
            }
        try {
            assertTimeoutPreemptively(TIME_LIMIT) {
                repeat(CYCLES) { cycle ->
                    val capture = StandardStreams.capture()
                    System.out.println("cycle $cycle")
                    val text: String = capture.end()
                    assertTrue("cycle $cycle" in text) { "cycle $cycle is not in its capture" }
                }
            }
        } finally {
            stop.set(true)
            writers.forEach { it.join(JOIN_MILLISECONDS) }
        }
        assertSame(out, System.out)
        assertSame(err, System.err)
    }

    private companion object {
        const val CYCLES = 20_000
        const val JOIN_MILLISECONDS = 5_000L
        val TIME_LIMIT: Duration = Duration.ofSeconds(60)
    }
}
