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
            payload.bootstrap.sha256=$sha
            payload.bootstrap.size=44399394
            payload.bootstrap.part.0=bootstrap.tar.gz
            payload.reh-web.sha256=${"b".repeat(64)}
            payload.reh-web.size=219456542
            payload.reh-web.part.0=reh-web.part000
            payload.reh-web.part.1=reh-web.part001
            build.run=46280518245
            """.trimIndent()
        )
        assertEquals("2026-11-29.1", manifest.version)
        assertEquals(44399394L, manifest.entry("bootstrap").size)
        assertEquals("b".repeat(64), manifest.entry("reh-web").sha256)
        assertEquals(listOf("reh-web.part000", "reh-web.part001"), manifest.entry("reh-web").parts)
    }

    @Test
    fun `unknown keys are tolerated so CI can add fields`() {
        val manifest = BundleManifest.parse(
            "bundle.version=v1\nfuture.key=whatever\npayload.bootstrap.sha256=$sha\npayload.bootstrap.size=1\npayload.bootstrap.part.0=bootstrap.tar.gz\n"
        )
        assertEquals(1, manifest.entries.size)
    }

    @Test
    fun `missing version is rejected`() {
        try {
            BundleManifest.parse("payload.bootstrap.sha256=$sha\npayload.bootstrap.size=1\npayload.bootstrap.part.0=bootstrap.tar.gz\n")
            fail("expected a malformed-bundle failure")
        } catch (e: MalformedBundleException) {
            assertTrue(e.message!!.contains("bundle.version"))
        }
    }

    @Test
    fun `a digest that is not a sha256 is rejected`() {
        try {
            BundleManifest.parse("bundle.version=v1\npayload.bootstrap.sha256=deadbeef\npayload.bootstrap.size=1\npayload.bootstrap.part.0=bootstrap.tar.gz\n")
            fail("expected a malformed-bundle failure")
        } catch (e: MalformedBundleException) {
            assertTrue(e.message!!.contains("sha256"))
        }
    }

    @Test
    fun `an entry without a size is rejected rather than treated as empty`() {
        try {
            BundleManifest.parse("bundle.version=v1\npayload.bootstrap.sha256=$sha\npayload.bootstrap.part.0=bootstrap.tar.gz\n")
            fail("expected a malformed-bundle failure")
        } catch (e: MalformedBundleException) {
            assertTrue(e.message!!.contains("size"))
        }
    }

    @Test
    fun `unknown asset lookup names the asset`() {
        val manifest = BundleManifest.parse(
            "bundle.version=v1\npayload.bootstrap.sha256=$sha\npayload.bootstrap.size=1\npayload.bootstrap.part.0=bootstrap.tar.gz\n"
        )
        try {
            manifest.entry("reh-web")
            fail("expected a malformed-bundle failure")
        } catch (e: MalformedBundleException) {
            assertTrue(e.message!!.contains("reh-web"))
        }
    }
}
