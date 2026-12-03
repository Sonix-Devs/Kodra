package dev.sonixdevs.kodra.bundle

import java.io.File
import java.io.InputStream
import java.nio.charset.StandardCharsets
import java.util.zip.GZIPInputStream

/**
 * A streaming tar reader for the two bundles the APK carries.
 *
 * Written here rather than pulled in as a dependency because the archive is the trusted
 * part of the install but the device is not: the extractor has to refuse absolute paths
 * and `..` traversal itself, and it has to reproduce the executable bit, which a
 * copy-through-zip would lose — the prefix is full of executables.
 *
 * Supported: ustar and GNU tar as produced by `tar -czf` on a Linux runner — regular
 * files, directories, symlinks, hardlinks, pax extended headers (`x`) and GNU long names
 * (`L`). Everything else is skipped and reported, never written.
 */
object TarGz {
    private const val BLOCK = 512

    class UnsafeArchiveException(message: String) : IllegalStateException(message)

    data class Stats(var files: Int = 0, var directories: Int = 0, var links: Int = 0, var skipped: Int = 0)

    /**
     * Extracts [archive] into [destDir], reporting the number of *input* bytes consumed so
     * a caller can show progress. [log] receives one line per unusual entry.
     */
    fun extract(
        archive: InputStream,
        destDir: File,
        onBytes: (Long) -> Unit = {},
        log: (String) -> Unit = {},
    ): Stats {
        require(destDir.isDirectory || destDir.mkdirs()) { "cannot create ${destDir.absolutePath}" }
        val root = destDir.canonicalFile
        val stats = Stats()
        var consumed = 0L
        // Everything below reads the decompressed stream, never the raw archive.
        val input = GZIPInputStream(archive, 64 * 1024)

        fun readBlock(len: Int): ByteArray {
            val buffer = ByteArray(len)
            var read = 0
            while (read < len) {
                val n = input.read(buffer, read, len - read)
                if (n < 0) throw java.io.EOFException("truncated archive")
                read += n
            }
            consumed += len
            onBytes(consumed)
            return buffer
        }

        fun skipData(bytes: Long) {
            var left = bytes
            while (left > 0) {
                val chunk = readBlock(minOf(left, BLOCK.toLong()).toInt())
                left -= chunk.size
            }
        }

        var pendingName: String? = null
        var pendingSize: Long? = null

        var sawEnd = false
        while (true) {
            val header = try {
                readBlock(BLOCK)
            } catch (e: java.io.EOFException) {
                // Only a missing end-of-archive block ends up here. A stream that stops
                // mid-archive must fail: extracting half a runtime and calling it success
                // is how a device ends up with a prefix that starts and cannot run.
                if (!sawEnd) throw java.io.EOFException("archive ended without an end-of-archive marker")
                break
            }
            if (header.all { it == 0.toByte() }) {
                sawEnd = true
                break
            }

            val type = header[156].toInt().toChar()
            val rawSize = parseNumber(header, 124, 12)
            val prefix = cString(header, 345, 155)
            val nameInHeader = cString(header, 0, 100)
            val linkName = cString(header, 157, 100)

            // Metadata entries describe the next real entry; their payload is text.
            when (type) {
                'x', 'X', 'g', 'L', 'K' -> {
                    val payload = String(readBlock(roundUp(rawSize).toInt()), StandardCharsets.UTF_8)
                    if (type == 'L') pendingName = payload.substringBefore('\u0000').trim()
                    if (type == 'x' || type == 'X') {
                        payload.lineSequence().forEach { line ->
                            when {
                                line.startsWith("path=") -> pendingName = line.removePrefix("path=")
                                line.startsWith("size=") -> pendingSize = line.removePrefix("size=").toLongOrNull()
                            }
                        }
                    }
                    continue
                }
            }

            val name = pendingName ?: if (prefix.isEmpty()) nameInHeader else "$prefix/$nameInHeader"
            val size = pendingSize ?: rawSize
            pendingName = null
            pendingSize = null
            if (name.isEmpty()) {
                skipData(roundUp(size))
                stats.skipped++
                continue
            }

            val target = safeJoin(root, name)

            when (type) {
                '5' -> {
                    if (!target.isDirectory && !target.mkdirs()) log("mkdir failed: $name")
                    applyMode(target, header)
                    stats.directories++
                    skipData(roundUp(size))
                }
                '2' -> {
                    target.parentFile?.mkdirs()
                    if (target.exists() || java.nio.file.Files.isSymbolicLink(target.toPath())) target.delete()
                    try {
                        androidFreeSymlink(linkName, target)
                        stats.links++
                    } catch (e: Exception) {
                        // A symlink the kernel refuses is not worth failing an install
                        // over only if nothing needs it; report and continue.
                        log("symlink $name -> $linkName failed: ${e.message}")
                        stats.skipped++
                    }
                    skipData(roundUp(size))
                }
                '1' -> {
                    val source = safeJoin(root, linkName)
                    target.parentFile?.mkdirs()
                    if (source.isFile) {
                        source.copyTo(target, overwrite = true)
                        applyMode(target, header)
                        stats.links++
                    } else {
                        log("hardlink $name -> $linkName: source missing")
                        stats.skipped++
                    }
                    skipData(roundUp(size))
                }
                '0', '\u0000', '7', 'S' -> {
                    target.parentFile?.mkdirs()
                    target.outputStream().use { out ->
                        var left = size
                        while (left > 0) {
                            val chunk = readBlock(minOf(left, BLOCK.toLong()).toInt())
                            out.write(chunk)
                            left -= chunk.size
                        }
                    }
                    applyMode(target, header)
                    stats.files++
                    // Only the last short block is padding; reading it here keeps the
                    // stream aligned for the next header.
                    val padding = roundUp(size) - size
                    if (padding > 0) readBlock(padding.toInt())
                }
                else -> {
                    log("skipping tar entry type '$type': $name")
                    skipData(roundUp(size))
                    stats.skipped++
                }
            }
        }
        return stats
    }

    private fun safeJoin(root: File, name: String): File {
        val cleaned = name.trimStart('/')
        if (name.startsWith("/")) throw UnsafeArchiveException("absolute path in archive: $name")
        val candidate = File(root, cleaned).canonicalFile
        val rootPath = root.path + File.separator
        if (candidate != root && !candidate.path.startsWith(rootPath)) {
            throw UnsafeArchiveException("path escapes the install directory: $name")
        }
        if (cleaned.split('/').any { it == ".." }) {
            throw UnsafeArchiveException("'..' in archive path: $name")
        }
        return candidate
    }

    /** Symlink creation through NIO, so this class stays free of Android-only APIs. */
    private fun androidFreeSymlink(linkTarget: String, link: File) {
        java.nio.file.Files.createSymbolicLink(link.toPath(), java.nio.file.Paths.get(linkTarget))
    }

    private fun roundUp(size: Long): Long = if (size % BLOCK == 0L) size else size + (BLOCK - size % BLOCK)

    private fun cString(bytes: ByteArray, offset: Int, length: Int): String {
        var end = offset
        while (end < offset + length && end < bytes.size && bytes[end] != 0.toByte()) end++
        return String(bytes, offset, end - offset, StandardCharsets.UTF_8)
    }

    /** Octal, or GNU base-256 when the high bit of the first byte is set. */
    private fun parseNumber(bytes: ByteArray, offset: Int, length: Int): Long {
        if (bytes[offset].toInt() and 0x80 != 0) {
            var value = (bytes[offset].toInt() and 0x7f).toLong()
            for (i in 1 until length) value = (value shl 8) or (bytes[offset + i].toLong() and 0xff)
            return value
        }
        val text = cString(bytes, offset, length).trim().trimEnd('\u0000').trim()
        return if (text.isEmpty()) 0 else text.toLongOrNull(8) ?: 0
    }

    private fun applyMode(target: File, header: ByteArray) {
        val mode = parseNumber(header, 100, 8)
        if (mode == 0L) return
        val exec = mode and 0b001_001_001L != 0L
        if (exec) target.setExecutable(true, false) else if (!target.isDirectory) target.setExecutable(false, false)
        if (!target.isDirectory) target.setReadable(true, false)
        if (mode and 0b000_010_000L != 0L) target.setWritable(true, false)
    }
}
