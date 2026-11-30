package dev.sonixdevs.kodra.bundle

import java.io.File
import java.io.InputStream
import java.security.MessageDigest

/** The two assets and the manifest, behind an interface so JVM tests can supply fakes. */
interface BundleAssets {
    fun manifestText(): String
    fun open(asset: String): InputStream
}

/**
 * First-run installation of the payload the APK carries: the bionic prefix (node, git,
 * bash, node-pty) and the REH-web package that the server runs from.
 *
 * The order is deliberate — verify, then extract. A half-verified archive must never
 * reach the prefix, because a prefix that is *almost* right is worse than none: the
 * server starts, finds a program it cannot exec, and reports something unrelated.
 *
 * Idempotent by (bundle version, app version): the marker holds both, so a new APK
 * re-installs over the old prefix and a plain relaunch does not pay for 44 MB again.
 */
class BundleInstaller(
    private val assets: BundleAssets,
    private val filesDir: File,
    private val appVersion: String,
) {
    data class Layout(val prefix: File, val home: File, val tmp: File, val reh: File)

    class VerificationException(message: String) : IllegalStateException(message)

    companion object {
        /** Payload names as the manifest spells them. */
        const val BOOTSTRAP = "bootstrap"
        const val REH = "reh-web"
        private const val MARKER = "bootstrap/version"
    }

    fun layout(): Layout {
        val prefix = File(filesDir, "usr")
        val home = File(filesDir, "home")
        return Layout(prefix, home, File(prefix, "tmp"), File(prefix, "lib/node_modules/kodra-reh"))
    }

    fun markerFile(): File = File(filesDir, MARKER)

    private fun expectedMarker(manifest: BundleManifest) = "$appVersion+${manifest.version}"

    fun needsInstall(manifest: BundleManifest = manifest()): Boolean {
        val marker = markerFile()
        if (!marker.isFile) return true
        return marker.readText().trim() != expectedMarker(manifest)
    }

    fun manifest(): BundleManifest = BundleManifest.parse(assets.manifestText())

    /**
     * Installs when the marker does not match. [onProgress] gets a short phase label and a
     * percentage; the heavy phases dominate so the bar moves at a believable rate.
     */
    fun installIfNeeded(
        onProgress: (phase: String, percent: Int) -> Unit = { _, _ -> },
        log: (String) -> Unit = {},
    ): Layout {
        val layout = layout()
        val manifest = manifest()
        layout.prefix.mkdirs()
        layout.home.mkdirs()
        layout.tmp.mkdirs()
        if (!needsInstall(manifest)) {
            onProgress("already installed", 100)
            return layout
        }

        val staging = File(filesDir, "bootstrap/staging").apply { mkdirs() }
        try {
            onProgress("verifying runtime", 0)
            val bootstrap = verify(BOOTSTRAP, manifest, staging) { pct -> onProgress("verifying runtime", pct * 35 / 100) }
            val reh = verify(REH, manifest, staging) { pct -> onProgress("verifying server", 50 + pct * 15 / 100) }

            onProgress("installing runtime", 65)
            layout.prefix.mkdirs()
            bootstrap.inputStream().use { input ->
                val stats = TarGz.extract(input, layout.prefix, log = log)
                log("runtime: ${stats.files} files, ${stats.directories} dirs, ${stats.links} links, ${stats.skipped} skipped")
            }

            onProgress("installing server", 85)
            // The REH tree is entirely replaceable content — no user data lives in it — so a
            // reinstall starts from an empty directory. Extracting over the previous version
            // would leave files that the new bundle removed, and a stale `out/*.js` is a
            // server that fails in ways nothing in the log explains.
            layout.reh.deleteRecursively()
            layout.reh.mkdirs()
            reh.inputStream().use { input ->
                val stats = TarGz.extract(input, layout.reh, log = log)
                log("server: ${stats.files} files, ${stats.directories} dirs, ${stats.links} links, ${stats.skipped} skipped")
            }

            markerFile().apply { parentFile?.mkdirs() }.writeText(expectedMarker(manifest) + "\n")
            onProgress("ready", 100)
            return layout
        } finally {
            // Staging is pure cost once extracted; a failed run must not leave 260 MB behind.
            staging.deleteRecursively()
        }
    }

    /** Streams a payload's parts to staging, hashing as it goes. Returns the staged file. */
    private fun verify(
        payload: String,
        manifest: BundleManifest,
        staging: File,
        onPercent: (Int) -> Unit,
    ): File {
        val entry = manifest.entry(payload)
        val target = File(staging, "$payload.tar.gz")
        val digest = MessageDigest.getInstance("SHA-256")
        var written = 0L
        // Parts are concatenated in the order the manifest lists them; the digest and the
        // length are those of the whole payload, so a missing or reordered part fails here
        // rather than inside the extractor.
        val joined = java.io.SequenceInputStream(
            java.util.Collections.enumeration(entry.parts.map { assets.open(it) })
        )
        joined.use { input ->
            target.outputStream().use { out ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    digest.update(buffer, 0, n)
                    out.write(buffer, 0, n)
                    written += n
                    if (entry.size > 0) onPercent(((written * 100) / entry.size).toInt().coerceIn(0, 100))
                }
            }
        }
        if (written != entry.size) {
            throw VerificationException("$payload is $written bytes, manifest says ${entry.size}")
        }
        val actual = digest.digest().joinToString("") { "%02x".format(it) }
        if (actual != entry.sha256) {
            throw VerificationException("$payload sha256 is $actual, manifest says ${entry.sha256}")
        }
        return target
    }
}
