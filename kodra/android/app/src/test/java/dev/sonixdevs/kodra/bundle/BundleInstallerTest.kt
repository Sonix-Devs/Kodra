package dev.sonixdevs.kodra.bundle

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import java.nio.file.Files
import java.security.MessageDigest

class BundleInstallerTest {
    private class FakeAssets(private val files: Map<String, ByteArray>) : BundleAssets {
        override fun manifestText(): String = files.getValue(BundleManifest.ASSET).toString(Charsets.UTF_8)
        override fun open(asset: String): InputStream =
            ByteArrayInputStream(files[asset] ?: error("no asset $asset"))
    }

    private fun sha(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun fixture(
        bootstrap: ByteArray = TarFixture()
            .file("bin/node", "node!", mode = 0b111_101_101)
            .file("bin/bash", "bash!", mode = 0b111_101_101)
            .gzBytes(),
        reh: ByteArray = TarFixture().file("out/server-main.js", "console.log(1)").gzBytes(),
        version: String = "b1",
        bootstrapSha: String? = null,
        splitReh: Boolean = false,
    ): Map<String, ByteArray> {
        val files = HashMap<String, ByteArray>()
        val manifest = buildString {
            appendLine("bundle.version=$version")
            appendLine("payload.bootstrap.sha256=${bootstrapSha ?: sha(bootstrap)}")
            appendLine("payload.bootstrap.size=${bootstrap.size}")
            appendLine("payload.bootstrap.part.0=bootstrap.tar.gz")
            files["bootstrap.tar.gz"] = bootstrap
            if (splitReh) {
                // Two parts, listing order and digest as CI writes them for a split payload.
                val cut = reh.size / 2
                files["reh-web.part000"] = reh.copyOfRange(0, cut)
                files["reh-web.part001"] = reh.copyOfRange(cut, reh.size)
                appendLine("payload.reh-web.sha256=${sha(reh)}")
                appendLine("payload.reh-web.size=${reh.size}")
                appendLine("payload.reh-web.part.0=reh-web.part000")
                appendLine("payload.reh-web.part.1=reh-web.part001")
            } else {
                files["reh-web.tar.gz"] = reh
                appendLine("payload.reh-web.sha256=${sha(reh)}")
                appendLine("payload.reh-web.size=${reh.size}")
                appendLine("payload.reh-web.part.0=reh-web.tar.gz")
            }
            appendLine("build.run=12345")
        }
        files[BundleManifest.ASSET] = manifest.toByteArray()
        return files
    }

    private fun installer(files: Map<String, ByteArray>, dir: File, appVersion: String = "1.0") =
        BundleInstaller(FakeAssets(files), dir, appVersion)

    @Test
    fun `installs both bundles and records the marker`() {
        val dir = Files.createTempDirectory("kodra-install").toFile()
        val phases = mutableListOf<String>()
        val layout = installer(fixture(), dir).installIfNeeded({ phase, _ -> phases.add(phase) })

        assertEquals("node!", File(layout.prefix, "bin/node").readText())
        assertTrue(File(layout.prefix, "bin/node").canExecute())
        assertEquals("console.log(1)", File(layout.reh, "out/server-main.js").readText())
        assertTrue(layout.tmp.isDirectory)
        assertEquals("1.0+b1", installer(fixture(), dir).markerFile().readText().trim())
        assertTrue(phases.contains("installing runtime"))
        assertEquals("ready", phases.last())
        assertFalse("staging must not survive the install", File(dir, "bootstrap/staging").exists())
    }

    @Test
    fun `second install is a no-op`() {
        val dir = Files.createTempDirectory("kodra-install").toFile()
        installer(fixture(), dir).installIfNeeded()
        val marker = File(dir, "bootstrap/version")
        val before = marker.lastModified()
        Thread.sleep(1100)
        var extracted = false
        val layout = installer(fixture(), dir).installIfNeeded(
            onProgress = { phase, _ -> if (phase == "installing runtime") extracted = true },
        )
        assertFalse("already installed, yet it extracted again", extracted)
        assertEquals(before, marker.lastModified())
        assertTrue(layout.prefix.isDirectory)
    }

    @Test
    fun `a new bundle version reinstalls over the old prefix`() {
        val dir = Files.createTempDirectory("kodra-install").toFile()
        installer(fixture(), dir).installIfNeeded()
        assertTrue(installer(fixture(version = "b2"), dir).needsInstall())
        installer(fixture(version = "b2"), dir).installIfNeeded()
        assertEquals("1.0+b2", File(dir, "bootstrap/version").readText().trim())
    }

    @Test
    fun `a new app version reinstalls even with the same bundle`() {
        val dir = Files.createTempDirectory("kodra-install").toFile()
        installer(fixture(), dir, appVersion = "1.0").installIfNeeded()
        assertTrue(installer(fixture(), dir, appVersion = "1.1").needsInstall())
    }

    @Test
    fun `digest mismatch fails before anything is extracted`() {
        val dir = Files.createTempDirectory("kodra-install").toFile()
        val files = fixture(bootstrapSha = "0".repeat(64))
        try {
            installer(files, dir).installIfNeeded()
            fail("expected a verification failure")
        } catch (e: BundleInstaller.VerificationException) {
            assertTrue(e.message!!.contains("bootstrap"))
        }
        assertFalse("nothing may be written to the prefix", File(dir, "usr/bin/node").exists())
        assertFalse("staging must be cleaned up", File(dir, "bootstrap/staging").exists())
    }

    @Test
    fun `truncated asset fails on size before the digest`() {
        val dir = Files.createTempDirectory("kodra-install").toFile()
        val bootstrap = TarFixture().file("bin/node", "node!").gzBytes()
        val files = fixture(bootstrap = bootstrap).toMutableMap()
        files["bootstrap.tar.gz"] = bootstrap.copyOf(bootstrap.size - 8)
        try {
            installer(files, dir).installIfNeeded()
            fail("expected a verification failure")
        } catch (e: BundleInstaller.VerificationException) {
            assertTrue(e.message!!.contains("bytes"))
        }
    }

    @Test
    fun `a payload split across parts is joined before it is verified`() {
        val dir = Files.createTempDirectory("kodra-install").toFile()
        val layout = installer(fixture(splitReh = true), dir).installIfNeeded()
        assertEquals("console.log(1)", File(layout.reh, "out/server-main.js").readText())
    }

    @Test
    fun `a missing part fails instead of installing half a server`() {
        val dir = Files.createTempDirectory("kodra-install").toFile()
        val files = fixture(splitReh = true).toMutableMap()
        files.remove("reh-web.part001")
        try {
            installer(files, dir).installIfNeeded()
            fail("expected a failure")
        } catch (e: Exception) {
            // Any failure is acceptable here; what matters is that nothing was installed.
            assertFalse(File(dir, "usr/lib/node_modules/kodra-reh/out/server-main.js").exists())
        }
    }

    @Test
    fun `a reinstall replaces the server tree instead of mixing versions`() {
        val dir = Files.createTempDirectory("kodra-install").toFile()
        installer(fixture(), dir).installIfNeeded()
        val stale = File(dir, "usr/lib/node_modules/kodra-reh/out/removed-in-this-version.js")
        stale.parentFile.mkdirs()
        stale.writeText("old")
        installer(fixture(version = "b2"), dir).installIfNeeded()
        assertFalse("files the new bundle does not carry must be gone", stale.exists())
        assertTrue(File(dir, "usr/lib/node_modules/kodra-reh/out/server-main.js").exists())
    }

    @Test
    fun `a failed extraction leaves no marker, so the next launch retries`() {
        val dir = Files.createTempDirectory("kodra-install").toFile()
        // A gzip stream of bytes that are not a tar: the digest and the length are honest, so
        // verification passes and the extractor is the thing that fails. This is what a
        // half-written download or a full disk looks like from the installer's side.
        val garbage = java.io.ByteArrayOutputStream().also { out ->
            java.util.zip.GZIPOutputStream(out).use { it.write(ByteArray(1024) { 0x41 }) }
        }.toByteArray()
        val files = fixture(reh = garbage)
        try {
            installer(files, dir).installIfNeeded()
            fail("expected the extraction to fail")
        } catch (e: Exception) {
            // Any failure will do; what matters is the state it leaves behind.
        }
        assertFalse("no marker may survive a failed extraction", File(dir, "bootstrap/version").exists())
        assertTrue("the next launch must try again", installer(files, dir).needsInstall())
    }

    @Test
    fun `manifest without an entry is rejected by name`() {
        val dir = Files.createTempDirectory("kodra-install").toFile()
        val files = fixture().toMutableMap()
        files[BundleManifest.ASSET] = """
            bundle.version=b1
            payload.bootstrap.sha256=${sha(files.getValue("bootstrap.tar.gz"))}
            payload.bootstrap.size=${files.getValue("bootstrap.tar.gz").size}
            payload.bootstrap.part.0=bootstrap.tar.gz
        """.trimIndent().toByteArray()
        try {
            installer(files, dir).installIfNeeded()
            fail("expected a malformed-bundle failure")
        } catch (e: MalformedBundleException) {
            assertTrue(e.message!!.contains("reh-web"))
        }
    }
}
