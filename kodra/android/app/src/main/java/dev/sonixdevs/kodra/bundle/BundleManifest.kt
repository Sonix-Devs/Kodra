package dev.sonixdevs.kodra.bundle

/**
 * The contents of `assets/bundle-manifest.properties`, written by CI when it stages the
 * bootstrap prefix and the REH-web package into the APK.
 *
 * Plain properties rather than JSON on purpose: the parser then has no dependency that
 * differs between the device (org.json) and a JVM unit test, and the file stays readable
 * in `unzip -p`. Every asset the installer knows about must be listed, with both its
 * digest and its exact length — a truncated download and a wrong file both have to fail,
 * and a digest alone would still pass if the tail were replaced by padding.
 */
data class BundleManifest(
    /** Identity of this bundle: what the marker file records so a new APK re-installs. */
    val version: String,
    val entries: Map<String, Entry>,
) {
    data class Entry(val sha256: String, val size: Long)

    fun entry(asset: String): Entry =
        entries[asset] ?: throw MalformedBundleException("bundle manifest does not list $asset")

    companion object {
        const val ASSET = "bundle-manifest.properties"

        fun parse(text: String): BundleManifest {
            var version: String? = null
            val entries = LinkedHashMap<String, Entry>()
            text.lineSequence().forEachIndexed { index, raw ->
                val line = raw.trim()
                if (line.isEmpty() || line.startsWith("#")) return@forEachIndexed
                val key = line.substringBefore('=', "").trim()
                val value = line.substringAfter('=', "").trim()
                if (key.isEmpty() || '=' !in line) {
                    throw MalformedBundleException("line ${index + 1} is not key=value: '$line'")
                }
                when {
                    key == "bundle.version" -> version = value
                    key.endsWith(".sha256") -> {
                        val asset = key.removeSuffix(".sha256")
                        entries[asset] = entries[asset]?.copy(sha256 = value) ?: Entry(value, -1)
                    }
                    key.endsWith(".size") -> {
                        val asset = key.removeSuffix(".size")
                        val size = value.toLongOrNull()
                            ?: throw MalformedBundleException("$key is not a number: '$value'")
                        entries[asset] = entries[asset]?.copy(size = size) ?: Entry("", size)
                    }
                    // Unknown keys are tolerated on purpose: CI may add fields (a build id,
                    // a source run number) that an older APK does not care about.
                    else -> return@forEachIndexed
                }
            }
            val v = version ?: throw MalformedBundleException("bundle.version is missing")
            if (entries.isEmpty()) throw MalformedBundleException("no assets listed")
            entries.forEach { (asset, entry) ->
                if (entry.sha256.length != 64 || entry.sha256.any { it !in "0123456789abcdef" }) {
                    throw MalformedBundleException("$asset has no valid sha256")
                }
                if (entry.size < 0) throw MalformedBundleException("$asset has no size")
            }
            return BundleManifest(v, entries)
        }
    }
}

class MalformedBundleException(message: String) : IllegalStateException(message)
