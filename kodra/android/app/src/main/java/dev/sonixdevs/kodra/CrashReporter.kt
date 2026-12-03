package dev.sonixdevs.kodra

import android.content.Context
import android.util.Log
import java.io.File

/**
 * Writes the stack trace of an uncaught exception to disk before the process dies.
 *
 * A crash on a device the developer does not hold is otherwise invisible: the user sees the
 * launcher, and `adb logcat` is not available to them. Two locations are written because they
 * fail for different reasons — the app's external files directory needs no permission but is
 * awkward to reach, and `/storage/emulated/0/Kodra/crash.log` is easy to reach with any file
 * manager but needs all-files access, which the first run may not have granted yet.
 *
 * The file is read on the next launch and shown on screen (see [MainActivity.showErrorScreen]),
 * with a Copy button, so a report can be pasted without a cable.
 */
object CrashReporter {
    private const val TAG = "KodraCrash"
    const val FILE_NAME = "crash.log"

    fun install(context: Context) {
        val app = context.applicationContext
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            runCatching { write(app, thread, error) }
            // The default handler still runs: swallowing the crash would leave the process
            // alive in an unknown state, which is worse than the launcher appearing.
            if (previous != null) previous.uncaughtException(thread, error)
            else android.os.Process.killProcess(android.os.Process.myPid())
        }
    }

    /** Both files, in the order they are most likely to be reachable. */
    private fun targets(context: Context): List<File> = listOfNotNull(
        runCatching { File(context.getExternalFilesDir(null) ?: context.filesDir, FILE_NAME) }.getOrNull(),
        runCatching { File(BootstrapInstaller.SHARED_FOLDER, FILE_NAME) }.getOrNull(),
    )

    fun write(context: Context, thread: Thread, error: Throwable): String {
        val text = buildString {
            appendLine("Kodra crash report")
            appendLine("time: ${java.util.Date()}")
            appendLine("thread: ${thread.name}")
            appendLine("device: ${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL} / Android ${android.os.Build.VERSION.RELEASE} (API ${android.os.Build.VERSION.SDK_INT})")
            appendLine("app: ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
            appendLine()
            append(Log.getStackTraceString(error))
        }
        var saved = false
        for (file in targets(context)) {
            if (runCatching {
                    file.parentFile?.mkdirs()
                    file.writeText(text)
                }.isSuccess) saved = true
        }
        Log.e(TAG, if (saved) "crash written to $FILE_NAME" else "crash file could not be written")
        Log.e(TAG, text)
        return text
    }

    /** The previous run's report, if any, for the error screen on the next launch. */
    fun lastCrash(context: Context): String? = targets(context)
        .firstOrNull { it.isFile }
        ?.let { runCatching { it.readText() }.getOrNull() }
        ?.takeIf { it.isNotBlank() }

    fun clear(context: Context) {
        targets(context).forEach { file -> runCatching { file.delete() } }
    }
}
