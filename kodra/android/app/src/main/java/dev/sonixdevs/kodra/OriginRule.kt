package dev.sonixdevs.kodra

/**
 * The one place that decides whether a WebMessage came from the workbench.
 *
 * It is separate from [WorkbenchBridge] and free of Android types on purpose: the rule that
 * matters — "*" as a WebKit fallback must not mean "anything goes" — is then unit-testable on
 * the JVM, which is the only place it can be tested without a device.
 *
 * An origin here is scheme + host + port, no trailing slash, e.g. `http://127.0.0.1:41234`.
 * The WebView reports `"null"` for opaque origins (a sandboxed frame, a data: document); that
 * must never match, and neither must a different port on the same host.
 */
object OriginRule {
    /** The origin rule the server actually bound to. */
    fun forLoopback(host: String, port: Int): String = "http://$host:$port"

    /**
     * Normalizes what the provider reports: a trailing slash is legal in a URL and not part
     * of an origin, while an empty string or "null" is not an origin at all.
     */
    fun normalize(source: String?): String? {
        val trimmed = source?.trim()?.trimEnd('/') ?: return null
        if (trimmed.isEmpty() || trimmed == "null") return null
        return trimmed
    }

    /**
     * False when nothing is configured yet: before the server has bound there is no origin
     * to trust, and the bridge must stay closed rather than open.
     */
    fun isAllowed(allowed: Set<String>, source: String?): Boolean {
        if (allowed.isEmpty()) return false
        val origin = normalize(source) ?: return false
        return origin in allowed
    }
}
