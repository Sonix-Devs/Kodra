package dev.sonixdevs.kodra.bundle

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class BundleManifestTest {
    private val sha = "a".repeat(64)

    @Test
    fun `parses every asset with digest and size`() {
        val manifest = BundleManifest.parse(
            """
            # written by CI
            bundle.version=2026-11-29.1
            bootstrap.tar.gz.sha256=$sha
            bootstrap.tar.gz.size=44399394
            reh-web.tar.gz.sha256=${"b".repeat(64)}
            reh-web.tar.gz.size=219456542
            build.run=46280518245
            """.trimIndent()
        )
        assertEquals("2026-11-29.1", manifest.version)
        assertEquals(44399394L, manifest.entry("bootstrap.tar.gz").size)
        assertEquals("b".repeat(64), manifest.entry("reh-web.tar.gz").sha256)
    }

    @Test
    fun `unknown keys are tolerated so CI can add fields`() {
        val manifest = BundleManifest.parse(
            "bundle.version=v1\nfuture.key=whatever\nbootstrap.tar.gz.sha256=$sha\nbootstrap.tar.gz.size=1\n"
        )
        assertEquals(1, manifest.entries.size)
    }

    @Test
    fun `missing version is rejected`() {
        try {
            BundleManifest.parse("bootstrap.tar.gz.sha256=$sha\nbootstrap.tar.gz.size=1\n")
            fail("expected a malformed-bundle failure")
        } catch (e: MalformedBundleException) {
            assertTrue(e.message!!.contains("bundle.version"))
        }
    }

    @Test
    fun `a digest that is not a sha256 is rejected`() {
        try {
            BundleManifest.parse("bundle.version=v1\nbootstrap.tar.gz.sha256=deadbeef\nbootstrap.tar.gz.size=1\n")
            fail("expected a malformed-bundle failure")
        } catch (e: MalformedBundleException) {
            assertTrue(e.message!!.contains("sha256"))
        }
    }

    @Test
    fun `an entry without a size is rejected rather than treated as empty`() {
        try {
            BundleManifest.parse("bundle.version=v1\nbootstrap.tar.gz.sha256=$sha\n")
            fail("expected a malformed-bundle failure")
        } catch (e: MalformedBundleException) {
            assertTrue(e.message!!.contains("size"))
        }
    }

    @Test
    fun `unknown asset lookup names the asset`() {
        val manifest = BundleManifest.parse("bundle.version=v1\nbootstrap.tar.gz.sha256=$sha\nbootstrap.tar.gz.size=1\n")
        try {
            manifest.entry("reh-web.tar.gz")
            fail("expected a malformed-bundle failure")
        } catch (e: MalformedBundleException) {
            assertTrue(e.message!!.contains("reh-web.tar.gz"))
        }
    }
}
