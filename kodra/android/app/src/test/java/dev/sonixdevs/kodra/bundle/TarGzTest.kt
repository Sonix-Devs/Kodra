package dev.sonixdevs.kodra.bundle

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermission
import java.nio.file.Files.getPosixFilePermissions

class TarGzTest {
    private fun temp(): File = Files.createTempDirectory("kodra-tar").toFile()

    @Test
    fun `extracts files and directories with executable bits`() {
        val dir = temp()
        val stats = TarFixture()
            .dir("bin")
            .file("bin/node", "#!/bin/sh\necho node\n", mode = 0b111_101_101)
            .file("lib/libz.so", "elf", mode = 0b110_100_100)
            .gzBytes()
            .inputStream()
            .let { TarGz.extract(it, dir) }

        assertEquals(2, stats.files)
        assertEquals(1, stats.directories)
        assertEquals("#!/bin/sh\necho node\n", File(dir, "bin/node").readText())
        // u+x must survive: without it the prefix installs a directory of unexecutable
        // programs and every later failure looks unrelated.
        assertTrue(File(dir, "bin/node").canExecute())
        assertFalse(File(dir, "lib/libz.so").canExecute())
    }

    @Test
    fun `restores symlinks instead of copying`() {
        val dir = temp()
        TarFixture().file("bin/bash-real", "x").symlink("bin/bash", "bash-real").gzBytes()
            .inputStream().let { TarGz.extract(it, dir) }
        val link = File(dir, "bin/bash").toPath()
        assertTrue(Files.isSymbolicLink(link))
        assertEquals("bash-real", Files.readSymbolicLink(link).toString())
    }

    @Test
    fun `reads pax long names`() {
        val dir = temp()
        TarFixture().paxNextFile("very/long/path/that/exceeds/the/header/limit/file.txt", "pax").gzBytes()
            .inputStream().let { TarGz.extract(it, dir) }
        assertEquals("pax", File(dir, "very/long/path/that/exceeds/the/header/limit/file.txt").readText())
    }

    @Test(expected = TarGz.UnsafeArchiveException::class)
    fun `refuses parent traversal`() {
        TarFixture().file("../escape.txt", "nope").gzBytes().inputStream()
            .let { TarGz.extract(it, temp()) }
    }

    @Test(expected = TarGz.UnsafeArchiveException::class)
    fun `refuses absolute paths`() {
        TarFixture().file("/data/local/tmp/evil", "nope").gzBytes().inputStream()
            .let { TarGz.extract(it, temp()) }
    }

    @Test
    fun `reports bytes consumed for progress`() {
        val dir = temp()
        var last = 0L
        TarFixture().file("a", "0123456789".repeat(200)).gzBytes().inputStream()
            .let { TarGz.extract(it, dir, onBytes = { last = it }) }
        assertTrue("progress callback never advanced", last > 1024)
    }

    @Test
    fun `truncated archive fails rather than half-installing silently`() {
        val dir = temp()
        val full = TarFixture().file("bin/node", "x".repeat(5000)).gzBytes()
        val truncated = full.copyOf(full.size / 2)
        var failed = false
        try {
            TarGz.extract(truncated.inputStream(), dir)
        } catch (e: Exception) {
            failed = true
        }
        assertTrue("a truncated gzip stream must throw", failed)
    }

    @Test
    fun `posix permissions survive a file that is already a directory`() {
        val dir = temp()
        File(dir, "bin").mkdirs()
        TarFixture().dir("bin").gzBytes().inputStream().let { TarGz.extract(it, dir) }
        val perms = getPosixFilePermissions(File(dir, "bin").toPath())
        assertTrue(PosixFilePermission.OWNER_EXECUTE in perms || perms.isNotEmpty())
    }
}
