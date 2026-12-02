package dev.sonixdevs.kodra

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The device report that started this: "the server did not bind within 60s" about a process
 * that had already exited. These cases pin the two outcomes apart, and pin that a silent
 * server says so instead of showing an empty report.
 */
class ServerOutputTest {
    @Test
    fun `an exited server is described by its exit code`() {
        val text = ServerOutput.describe(
            exitCode = 1,
            tail = listOf("linker: warning", "Error: Cannot find module 'x'"),
            logTail = "",
            timeoutSeconds = 60,
        )
        assertTrue(text.contains("exited with code 1"))
        assertFalse(text.contains("still running"))
        assertTrue(text.contains("Cannot find module"))
    }

    @Test
    fun `a server that is still running is described as a timeout`() {
        val text = ServerOutput.describe(
            exitCode = null,
            tail = listOf("Starting server..."),
            logTail = "",
            timeoutSeconds = 60,
        )
        assertTrue(text.contains("still running after 60s"))
        assertFalse(text.contains("exited with code"))
    }

    @Test
    fun `silence is reported as silence`() {
        val text = ServerOutput.describe(exitCode = 1, tail = emptyList(), logTail = "", timeoutSeconds = 60)
        assertTrue(text.contains("wrote nothing"))
    }

    @Test
    fun `the server's own log is appended when it exists`() {
        val text = ServerOutput.describe(
            exitCode = 1,
            tail = emptyList(),
            logTail = "== main.log\n[error] listen EPERM",
            timeoutSeconds = 60,
        )
        assertTrue(text.contains("Server log:"))
        assertTrue(text.contains("listen EPERM"))
    }

    @Test
    fun `the tail keeps arrival order and a bounded size`() {
        val tail = ServerOutput.Tail(limit = 5)
        (1..9).forEach { tail.add("line $it") }
        assertEquals(listOf("line 5", "line 6", "line 7", "line 8", "line 9"), tail.last(10))
        assertEquals(listOf("line 8", "line 9"), tail.last(2))
    }
}
