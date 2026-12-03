package dev.sonixdevs.kodra

/**
 * What the server said before it failed, in a form that fits on a tablet screen.
 *
 * The first device failure was reported as "the server did not bind within 60s", which was
 * wrong twice: the process had already exited, and its output — the only account of why —
 * was dropped on the floor. Node writes its console output to a pipe asynchronously, so a
 * server that calls `process.exit()` can exit before a single line is flushed; what survives
 * is the tail of whatever arrived plus the log files the server writes itself.
 *
 * Kept free of Android types so the wording is unit-tested: an operator reading the error
 * screen learns whether the process exited (and with which code) or was still running.
 */
object ServerOutput {
    /** How many of the most recent lines the report carries. */
    const val TAIL_LINES = 40

    /** A bounded tail of the child's output, in arrival order. */
    class Tail(private val limit: Int = 200) {
        private val lines = ArrayDeque<String>()

        @Synchronized
        fun add(line: String) {
            lines.addLast(line)
            while (lines.size > limit) lines.removeFirst()
        }

        @Synchronized
        fun last(count: Int = TAIL_LINES): List<String> = lines.toList().takeLast(count)
    }

    /**
     * @param exitCode the process's exit status, or null when it was still running when the
     *     deadline expired (the two cases need different advice).
     * @param tail the last lines the server wrote, oldest first.
     * @param logTail the tail of the server's own log files, which survive `process.exit()`.
     */
    fun describe(
        exitCode: Int?,
        tail: List<String>,
        logTail: String,
        timeoutSeconds: Int,
    ): String = buildString {
        if (exitCode != null) {
            appendLine("The workbench server exited with code $exitCode before it bound a port.")
        } else {
            appendLine("The workbench server was still running after ${timeoutSeconds}s without binding a port.")
        }
        appendLine()
        if (tail.isNotEmpty()) {
            appendLine("Last output (${tail.size} lines):")
            appendLine(tail.joinToString("\n"))
        } else {
            appendLine("The server wrote nothing: not one line on stdout or stderr.")
        }
        if (logTail.isNotBlank()) {
            appendLine()
            appendLine("Server log:")
            appendLine(logTail)
        }
        appendLine()
        appendLine(
            "What to check: the runtime at " + PATH_HINT + " must execute, and the server's " +
                "own log in the app's files directory says why it stopped."
        )
    }

    const val PATH_HINT = "files/usr/bin/node"
}
