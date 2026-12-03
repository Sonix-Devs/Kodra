package dev.sonixdevs.kodra.bundle

import java.io.ByteArrayOutputStream
import java.util.zip.GZIPOutputStream

/**
 * Builds the archives the tests extract. Deliberately a real ustar writer rather than a
 * canned byte array: the point of these tests is that the reader agrees with `tar -czf`,
 * and a fixture captured once would not catch a reader that only handles what that one
 * archive happened to contain.
 */
class TarFixture {
    private val out = ByteArrayOutputStream()

    fun file(name: String, content: String, mode: Int = 0b110_100_100, mtime: Long = 1_700_000_000) =
        entry(name, content.toByteArray(), '0', "", mode, mtime)

    fun fileBytes(name: String, content: ByteArray, mode: Int = 0b110_100_100) =
        entry(name, content, '0', "", mode)

    fun dir(name: String, mode: Int = 0b111_101_101) = entry("$name/", ByteArray(0), '5', "", mode)

    fun symlink(name: String, target: String) = entry(name, ByteArray(0), '2', target, 0b111_111_111)

    fun paxNextFile(name: String, content: String): TarFixture {
        val body = "path=$name\n".toByteArray()
        entry("PaxHeaders/x", body, 'x', "", 0b110_100_100)
        return entry(name, content.toByteArray(), '0', "", 0b110_100_100)
    }

    private fun entry(
        name: String,
        data: ByteArray,
        type: Char,
        link: String,
        mode: Int,
        mtime: Long = 1_700_000_000,
    ): TarFixture {
        val header = ByteArray(512)
        putString(header, 0, 100, name)
        putOctal(header, 100, 8, mode.toLong())
        putOctal(header, 108, 8, 0)
        putOctal(header, 116, 8, 0)
        putOctal(header, 124, 12, data.size.toLong())
        putOctal(header, 136, 12, mtime)
        header[156] = type.code.toByte()
        putString(header, 157, 100, link)
        putString(header, 257, 6, "ustar")
        putString(header, 263, 2, "00")
        putString(header, 265, 32, "root")
        putString(header, 297, 32, "root")
        // Checksum: computed with the field filled by spaces, stored as six octal digits.
        for (i in 148 until 156) header[i] = ' '.code.toByte()
        var sum = 0L
        header.forEach { sum += it.toLong() and 0xff }
        putOctal(header, 148, 7, sum)
        header[155] = 0
        out.write(header)
        if (data.isNotEmpty()) {
            out.write(data)
            val pad = (512 - data.size % 512) % 512
            if (pad > 0) out.write(ByteArray(pad))
        }
        // Builders chain, so each one has to hand the fixture back.
        return this
    }

    fun tarBytes(): ByteArray {
        val finished = ByteArrayOutputStream()
        finished.write(out.toByteArray())
        finished.write(ByteArray(1024)) // two zero blocks end the archive
        return finished.toByteArray()
    }

    fun gzBytes(): ByteArray {
        val gz = ByteArrayOutputStream()
        GZIPOutputStream(gz).use { it.write(tarBytes()) }
        return gz.toByteArray()
    }

    private fun putString(target: ByteArray, offset: Int, length: Int, value: String) {
        val bytes = value.toByteArray()
        System.arraycopy(bytes, 0, target, offset, minOf(bytes.size, length))
    }

    private fun putOctal(target: ByteArray, offset: Int, length: Int, value: Long) {
        // GNU tar writes "(length-1) octal digits, NUL" for the numeric fields.
        val text = java.lang.Long.toOctalString(value).padStart(length - 1, '0')
        putString(target, offset, length - 1, text)
        target[offset + length - 1] = 0
    }
}
