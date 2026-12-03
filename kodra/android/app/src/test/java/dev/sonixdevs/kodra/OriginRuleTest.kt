package dev.sonixdevs.kodra

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The bridge's authority check. These are the cases that decide whether a page can reach
 * device APIs, so each one is a behaviour, not an implementation detail.
 */
class OriginRuleTest {
    private val bound = OriginRule.forLoopback("127.0.0.1", 41234)
    private val allowed = setOf(bound)

    @Test
    fun `the bound origin is allowed`() {
        assertTrue(OriginRule.isAllowed(allowed, "http://127.0.0.1:41234"))
    }

    @Test
    fun `a trailing slash is the same origin`() {
        assertTrue(OriginRule.isAllowed(allowed, "http://127.0.0.1:41234/"))
    }

    @Test
    fun `another port on the same host is refused`() {
        // The wildcard-port rule that crashed the app would have allowed this.
        assertFalse(OriginRule.isAllowed(allowed, "http://127.0.0.1:41235"))
    }

    @Test
    fun `another host is refused`() {
        assertFalse(OriginRule.isAllowed(allowed, "http://localhost:41234"))
        assertFalse(OriginRule.isAllowed(allowed, "https://127.0.0.1:41234"))
        assertFalse(OriginRule.isAllowed(allowed, "http://127.0.0.1.evil.test:41234"))
    }

    @Test
    fun `opaque and missing origins are refused`() {
        assertFalse(OriginRule.isAllowed(allowed, "null"))
        assertFalse(OriginRule.isAllowed(allowed, null))
        assertFalse(OriginRule.isAllowed(allowed, ""))
    }

    @Test
    fun `nothing is allowed before the server has bound`() {
        assertFalse(OriginRule.isAllowed(emptySet(), "http://127.0.0.1:41234"))
    }

    @Test
    fun `the rule has no wildcard port`() {
        // The regression this fixes: `http://127.0.0.1:*` is not a legal origin rule and
        // WebViewCompat.addWebMessageListener threw IllegalArgumentException on it.
        assertEquals("http://127.0.0.1:41234", bound)
        assertFalse(bound.contains("*"))
    }
}
