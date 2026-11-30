package dev.sonixdevs.kodra

import android.content.Context
import android.system.Os
import android.util.Log
import dev.sonixdevs.kodra.bundle.BundleAssets
import dev.sonixdevs.kodra.bundle.BundleInstaller
import java.io.File
import java.io.FileNotFoundException
import java.io.InputStream

/**
 * First-run installation of the payload the APK carries: the bionic prefix ($PREFIX =
 * filesDir/usr — bash, git, node, node-pty) and the REH-web package the server runs from
 * ($PREFIX/lib/node_modules/kodra-reh).
 *
 * The extraction and verification live in [BundleInstaller] and [dev.sonixdevs.kodra.bundle.TarGz],
 * which are plain JVM code so the CI can unit-test them without a device; this object is
 * the Android half: where the assets come from, where the layout sits, and the two links
 * that make the sandbox feel like a filesystem.
 *
 * Layout (see kodra/prefix-layout.json):
 *   $PREFIX = /data/data/dev.sonixdevs.kodra/files/usr
 *   $HOME   = /data/data/dev.sonixdevs.kodra/files/home
 *   $HOME/storage -> /storage/emulated/0   (only when the symlink can be made)
 *   /storage/emulated/0/Kodra              (the shared project folder, created on first run)
 */
object BootstrapInstaller {
    private const val TAG = "KodraBootstrap"
    private const val PREFIX = "usr"
    const val SHARED_ROOT = "/storage/emulated/0"
    const val SHARED_FOLDER = "$SHARED_ROOT/Kodra"

    data class Layout(val prefix: File, val home: File, val tmp: File) {
        /** Where the REH-web package was unpacked; the server entry point lives here. */
        val reh: File get() = File(prefix, "lib/node_modules/kodra-reh")
        val shell: File get() = File(prefix, "bin/bash")
    }

    fun layout(context: Context): Layout {
        val prefix = File(context.filesDir, PREFIX)
        val home = File(context.filesDir, "home")
        return Layout(prefix, home, File(prefix, "tmp"))
    }

    /**
     * Installs when the marker does not match this APK, then makes sure the user-visible
     * directories exist. Runs off the UI thread — the service calls it from Dispatchers.IO.
     */
    fun installIfNeeded(
        context: Context,
        onProgress: (phase: String, percent: Int) -> Unit = { _, _ -> },
    ): Layout {
        val layout = layout(context)
        val installer = BundleInstaller(AssetBundleAssets(context), context.filesDir, BuildConfig.VERSION_NAME)
        try {
            installer.installIfNeeded(onProgress) { Log.i(TAG, it) }
        } catch (e: FileNotFoundException) {
            // A debug build made outside CI carries no payload. The app must still start
            // and say so, rather than crash before it can draw the error page.
            Log.w(TAG, "no bundle staged in assets (${e.message}); starting with an empty prefix")
            layout.prefix.mkdirs()
            File(layout.prefix, "bin").mkdirs()
            layout.tmp.mkdirs()
        }
        layout.home.mkdirs()
        layout.tmp.mkdirs()
        ensureUserDirs(layout)
        return layout
    }

    /**
     * `~/storage` is what a Termux user expects and what several guides assume; the shared
     * folder is where projects live so the file manager and Kodra see the same tree. Both
     * are best-effort: without all-files access (`/storage/emulated/0` not readable) they
     * are skipped and the workbench simply uses the app sandbox.
     */
    private fun ensureUserDirs(layout: Layout) {
        val link = File(layout.home, "storage")
        if (!link.exists()) {
            runCatching {
                Os.symlink(SHARED_ROOT, link.absolutePath)
                Log.i(TAG, "linked ~/storage -> $SHARED_ROOT")
            }.onFailure { Log.i(TAG, "~storage not linked: ${it.message}") }
        }
        runCatching {
            val shared = File(SHARED_FOLDER)
            if (!shared.isDirectory && !shared.mkdirs()) {
                Log.i(TAG, "$SHARED_FOLDER could not be created (no all-files access?)")
            }
        }
    }

    /**
     * The environment every child process gets. PATH starts with the prefix so `bash`,
     * `git`, `node` and the terminal resolve to the bundled ones; SHELL is what the
     * integrated terminal falls back to when no profile is configured.
     */
    fun busyBoxEnv(layout: Layout): Array<String> = arrayOf(
        "HOME=${layout.home.absolutePath}",
        "PREFIX=${layout.prefix.absolutePath}",
        "SHELL=${layout.shell.absolutePath}",
        "TERM=xterm-256color",
        "TMPDIR=${layout.tmp.absolutePath}",
        "LD_LIBRARY_PATH=${layout.prefix.absolutePath}/lib",
        "PATH=${layout.prefix.absolutePath}/bin:/system/bin:/system/xbin",
    )

    /** Assets carry the manifest next to the two archives; CI writes both in one step. */
    private class AssetBundleAssets(private val context: Context) : BundleAssets {
        override fun manifestText(): String = context.assets.open("bundle-manifest.properties")
            .use { it.readBytes().toString(Charsets.UTF_8) }

        override fun open(asset: String): InputStream = context.assets.open(asset)
    }
}
