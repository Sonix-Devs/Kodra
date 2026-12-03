package dev.sonixdevs.kodra

import android.content.Context
import java.io.File

/**
 * The `--require` preload that makes a dying node process explain itself, copied out of the
 * APK on first use.
 *
 * It exists because of a device report that could not be diagnosed: the server exited in two
 * seconds and the error screen said "did not bind within 60s", while its output — the only
 * account of why — was gone. `console.log` on a pipe is asynchronous and the VS Code server
 * calls `process.exit()` when startup fails, so the messages were still queued when the
 * process ended. The preload swaps console writes for `fs.writeSync` and prints the exit
 * stack.
 *
 * `kodra/bootstrap/lib/preload-exit.cjs` is the same file, run by CI; this copy is the one the
 * app executes, kept as an asset so there is exactly one source of truth in the repository and
 * no escaped JavaScript inside Kotlin.
 */
object ServerPreload {
    const val FILE_NAME = "preload-exit.cjs"

    /** Idempotent; returns the file that `node --require`s. */
    fun write(context: Context): File {
        val dir = File(context.filesDir, "logs").apply { mkdirs() }
        val file = File(dir, FILE_NAME)
        runCatching {
            if (!file.isFile || file.length() == 0L) {
                context.assets.open(FILE_NAME).use { input ->
                    file.outputStream().use { output -> input.copyTo(output) }
                }
            }
        }
        return file
    }
}
