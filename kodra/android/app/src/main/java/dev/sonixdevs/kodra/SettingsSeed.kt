package dev.sonixdevs.kodra

import android.content.Context
import android.util.Log
import java.io.File

/**
 * Seeds the workbench's user settings from the sample the repository ships
 * (docs/sample-settings.json, staged into assets verbatim by CI).
 *
 * Three rules, each of which is a requirement rather than an implementation detail:
 *
 * 1. The file is copied byte for byte. It is JSONC with comments, and VS Code accepts
 *    that, so rewriting it to valid JSON would change what the user sees in the editor.
 * 2. It is only written when absent. After the first launch the file belongs to the
 *    user; a new APK must not overwrite their edits.
 * 3. Nothing is filtered. Keys for extensions that are not installed have to survive
 *    untouched — the workbench keeps them, and dropping them here would make the file
 *    disagree with what the Settings UI shows after a round-trip.
 */
object SettingsSeed {
    private const val TAG = "KodraSettings"
    private const val ASSET = "settings.json"

    fun userDataDir(context: Context) = File(context.filesDir, "user-data")

    fun settingsFile(context: Context) = File(userDataDir(context), "User/settings.json")

    fun seedIfMissing(context: Context): File {
        val target = settingsFile(context)
        if (target.isFile) return target
        target.parentFile?.mkdirs()
        return try {
            context.assets.open(ASSET).use { input -> target.outputStream().use { input.copyTo(it) } }
            Log.i(TAG, "seeded ${target.absolutePath} from assets/$ASSET")
            target
        } catch (e: java.io.FileNotFoundException) {
            // A build without staged assets (local debug) simply has no defaults.
            Log.i(TAG, "no assets/$ASSET staged; leaving settings alone")
            target
        }
    }

    /**
     * The key-value pairs Kodra pins regardless of the sample file: they are what makes
     * the dialogs and the terminal behave on Android, and a user editing them can still
     * override them afterwards (they are written only into a freshly seeded file).
     */
    val pinnedDefaults: Map<String, String> = linkedMapOf(
        // Save As / Select Folder / Git Clone use the workbench's own dialog: Android has
        // no native dialog a server process can drive, and SAF only speaks over Intents.
        "window.dialogStyle" to "custom",
        "files.simpleDialog.enable" to "true",
        // The terminal profile the service's SHELL points at.
        "terminal.integrated.defaultProfile.linux" to "bash",
        "terminal.integrated.automationProfile.linux" to "bash",
        // No update checks: the channel is GitHub Releases.
        "update.mode" to "none",
    )
}
