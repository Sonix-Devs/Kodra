package dev.sonixdevs.kodra.bundle

/**
 * The contents of `assets/bundle-manifest.properties`, written by CI when it stages the
 * bootstrap prefix and the REH-web package into the APK.
 *
 * Plain properties rather than JSON on purpose: the parser then has no dependency that
 * differs between the device (org.json) and a JVM unit test, and the file stays readable
 * in `unzip -p`. Each payload records its digest, its exact length and the ordered list of
 * asset files that carry it — a payload may be split when it is too large to be one asset
 * (AAPT2 silently dropped a 213 MB asset; parts under 100 MB are the reliable shape).
 *
 * A digest alone is not enough: a truncated file must fail too, and a digest of a padded
 * file would still match if the padding were part of what was hashed.
 */
data class BundleManifest(
    /** Identity of this bundle: what the marker file records so a new APK re-installs. */
    val version: String,
    val entries: Map<String, Entry>,
) {
    data class Entry(val sha256: String, val size: Long, val parts: List<String>)

    fun entry(payload: String): Entry =
        entries[payload] ?: throw MalformedBundleException("bundle manifest does not list $payload")

    companion object {
        const val ASSET = "bundle-manifest.properties"

        fun parse(text: String): BundleManifest {
            var version: String? = null
            val digests = HashMap<String, String>()
            val sizes = HashMap<String, Long>()
            val parts = HashMap<String, MutableList<Pair<Int, String>>>()
            text.lineSequence().forEachIndexed { index, raw ->
                val line = raw.trim()
                if (line.isEmpty() || line.startsWith("#")) return@forEachIndexed
                if ('=' !in line) throw MalformedBundleException("line ${index + 1} is not key=value: '$line'")
                val key = line.substringBefore('=').trim()
                val value = line.substringAfter('=').trim()
                if (key.isEmpty()) throw MalformedBundleException("line ${index + 1} has no key")
                val field = key.split('.')
                when {
                    key == "bundle.version" -> version = value
                    field.size == 3 && field[0] == "payload" && field[2] == "sha256" -> digests[field[1]] = value
                    field.size == 3 && field[0] == "payload" && field[2] == "size" ->
                        sizes[field[1]] = value.toLongOrNull()
                            ?: throw MalformedBundleException("$key is not a number: '$value'")
                    field.size == 4 && field[0] == "payload" && field[2] == "part" -> {
                        val slot = field[3].toIntOrNull()
                            ?: throw MalformedBundleException("$key has a non-numeric part index")
                        parts.getOrPut(field[1]) { mutableListOf() }.add(slot to value)
                    }
                    // Unknown keys are tolerated on purpose: CI may add fields (a build id,
                    // a source run number) that an older APK does not care about.
                    else -> return@forEachIndexed
                }
            }
            val v = version ?: throw MalformedBundleException("bundle.version is missing")
            if (digests.isEmpty()) throw MalformedBundleException("no payloads listed")
            val entries = LinkedHashMap<String, Entry>()
            digests.forEach { (payload, digest) ->
                if (digest.length != 64 || digest.any { it !in "0123456789abcdef" }) {
                    throw MalformedBundleException("$payload has no valid sha256")
                }
                val size = sizes[payload] ?: throw MalformedBundleException("$payload has no size")
                if (size <= 0) throw MalformedBundleException("$payload has a non-positive size")
                val list = parts[payload]?.sortedBy { it.first }?.map { it.second }.orEmpty()
                if (list.isEmpty()) throw MalformedBundleException("$payload lists no asset file")
                entries[payload] = Entry(digest, size, list)
            }
            return BundleManifest(v, entries)
        }
    }
}

class MalformedBundleException(message: String) : IllegalStateException(message)
