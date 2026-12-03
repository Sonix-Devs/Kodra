package dev.sonixdevs.kodra

import android.content.Context
import android.util.Log
import java.io.BufferedReader
import java.io.File
import java.util.concurrent.atomic.AtomicReference

/**
 * Owns the local Node server child process (REH-web). Binds 127.0.0.1:0 + token.
 * All stdout/stderr is redacted via TokenManager.redact before Logcat.
 *
 * Lifecycle: KodraService.startForeground() → ensureBootstrap → start() → waitForPort()
 * Stop: destroy() → SIGTERM → 2s → SIGKILL, release wakeLock is service's job.
 */
class ServerProcess(private val context: Context) {
    private var proc: Process? = null
    private val bound: AtomicReference<Bound?> = AtomicReference(null)

    data class Bound(val host: String, val port: Int)

    // Regex for server print: "Web UI available at http://127.0.0.1:1234/?tkn=..."
    // and for new remoteExtensionHostAgentServer: "Server bound to 127.0.0.1:1234 (ipv4)"
    private val webUiPattern = Regex("""https?://(?<host>127\.0\.0\.1):(?<port>\d+)[^\\s]*tkn=""")
    private val boundPattern = Regex("""Server bound to (?<host>\S+):(?<port>\d+)""")

    fun start(tokenFile: File, layout: BootstrapInstaller.Layout): Bound {
        val node = File(layout.prefix, "bin/node")
        val serverJs = File(layout.reh, "out/server-main.js")
        val userData = File(context.filesDir, "user-data")
        val serverData = File(context.filesDir, "server-data")
        val extensions = File(context.filesDir, "extensions")
        // A build without the staged payload (see BootstrapInstaller) has no node and no
        // server; fail with a named exception so the activity can say which one is missing.
        if (!node.exists() || !serverJs.exists()) {
            Log.w(TAG, "Bootstrap not installed: node=${node.exists()} serverJs=${serverJs.exists()} — serving stub error page via KodraService")
            throw BootstrapMissingException("bootstrap not installed: node=$node exists=${node.exists()}, server=$serverJs exists=${serverJs.exists()}")
        }

        serverData.mkdirs()
        userData.mkdirs()
        extensions.mkdirs()

        // The flags mirror the invocation CI drives against the packaged server on a native
        // ARM64 runner (build/kodra/smokeTestPackagedServer.ts), which is the only invocation
        // of this server known to bind: --server-data-dir, --accept-server-license-terms and
        // --disable-telemetry included. The first device builds passed neither the data dir
        // nor the licence flag and the server exited before it logged anything.
        val flags = listOf(
            "--host", "127.0.0.1",
            "--port", "0",
            // The token file is the only credential. Passing --without-connection-token as
            // well is a hard parse error in serverConnectionToken.ts, and would disable
            // authentication anyway.
            "--connection-token-file", tokenFile.absolutePath,
            "--server-data-dir", serverData.absolutePath,
            "--user-data-dir", userData.absolutePath,
            // Extensions must be writable and must survive a runtime upgrade of the REH
            // package, so they live beside user-data instead of inside the unpacked tree.
            "--extensions-dir", extensions.absolutePath,
            "--disable-telemetry",
            "--accept-server-license-terms",
            // The server's own log survives the exit even when console output does not.
            "--log", if (BuildConfig.DEBUG) "trace" else "info",
        )

        // Two ways in, tried in order. The launcher is what the packaged server is meant to be
        // started with — it sets up the environment before exec'ing node — but it is a POSIX
        // shell script with a shebang Android cannot honour, so it runs under the prefix's
        // bash. Running out/server-main.js directly is the second attempt and needs no shell.
        val launcher = File(layout.reh, "bin")
            .listFiles()
            ?.firstOrNull { it.isFile && it.name != "node" }
        val attempts = buildList {
            if (launcher != null && layout.shell.exists()) {
                add("launcher ${launcher.name}" to listOf(layout.shell.absolutePath, launcher.absolutePath) + flags)
            }
            add("server-main.js" to listOf(node.absolutePath, serverJs.absolutePath) + flags)
        }

        val reports = mutableListOf<String>()
        for ((label, command) in attempts) {
            val result = runAttempt(label, command, layout, userData)
            if (result is AttemptResult.Started) return result.bound
            reports += (result as AttemptResult.Failed).report
        }
        val report = reports.joinToString("\n\n--- second attempt ---\n\n")
        writeServerLog(report)
        throw IllegalStateException(report)
    }

    /** `Started` rather than `Bound`: the nested name shadowed [ServerProcess.Bound]. */
    private sealed interface AttemptResult {
        data class Started(val bound: Bound) : AttemptResult
        data class Failed(val report: String) : AttemptResult
    }

    private fun runAttempt(
        label: String,
        command: List<String>,
        layout: BootstrapInstaller.Layout,
        userData: File,
    ): AttemptResult {
        val pb = ProcessBuilder(command).apply {
            // One place defines the child environment, so the server, the terminals it
            // spawns and any `git` they run all see the same PATH, HOME and SHELL.
            BootstrapInstaller.busyBoxEnv(layout).forEach { pair ->
                val name = pair.substringBefore('=')
                val value = pair.substringAfter('=')
                // A PATH from the app process is appended rather than replaced: /system/bin
                // is already covered, but vendor paths occasionally matter for DNS tools.
                if (name == "PATH") environment()[name] = "$value:${System.getenv("PATH") ?: ""}"
                else environment()[name] = value
            }
            environment()["NODE_PATH"] = "${layout.prefix.absolutePath}/lib/node_modules"
            // Kodra's own extensions (the `github` auth provider, the first-run dialog) find
            // the prefix through this rather than guessing it from HOME.
            environment()["KODRA_PREFIX"] = layout.prefix.absolutePath
            // --trace-exit prints a stack trace for every process.exit() the server calls and
            // --trace-uncaught for an uncaught throw; the preload makes the output survive the
            // exit at all. Without both, a server that fails in its first second leaves the
            // log with nothing in it, which is exactly what the tablet showed.
            val preload = ServerPreload.write(context)
            environment()["NODE_OPTIONS"] =
                "--trace-exit --trace-uncaught --require ${preload.absolutePath}"
            directory(layout.home)
            redirectErrorStream(true)
        }

        Log.i(TAG, "Starting ($label) ${pb.command().joinToString(" ")}".let(TokenManager::redact))
        // The usual reason this throws is the one the emulator test exists for: the payload's
        // binaries are aarch64 and the device is not. Name that in the exception, because the
        // IOException alone reads like a missing file.
        proc = try {
            pb.start()
        } catch (e: java.io.IOException) {
            return AttemptResult.Failed(
                "$label: could not execute ${command.first()}: ${e.message} — " +
                    "the bundled runtime is built for arm64 only, and exec from app storage " +
                    "must be permitted (targetSdk 28 allows it)"
            )
        }

        // Wait for the bound line — parse host:port for the WebView. A cold first start on a
        // slow tablet has to unpack nothing by this point but does load a large JS bundle,
        // and 15s was measured on a desktop runner, not on the device this runs on.
        val reader = proc!!.inputStream.bufferedReader()
        val tail = ServerOutput.Tail()
        val deadline = System.currentTimeMillis() + TIMEOUT_MS
        var line: String?
        while (System.currentTimeMillis() < deadline) {
            // EOF is not a timeout: the process is gone, and saying "did not bind within
            // 60s" about a server that died in two seconds sent the first device report
            // looking in the wrong place.
            line = reader.readLine() ?: break
            val redacted = TokenManager.redact(line)
            tail.add(redacted)
            Log.i(TAG, redacted)
            (parseBound(line) ?: parseBoundWebUi(line))?.let {
                bound.set(it)
                // Keep draining logs on background thread
                drainInBackground(reader, tail)
                return AttemptResult.Started(it)
            }
        }
        val exited = runCatching { proc?.let { if (it.isAlive) null else it.exitValue() } }.getOrNull()
        val report = runCatching {
            ServerOutput.describe(
                exitCode = exited,
                tail = tail.last(),
                logTail = serverLogTail(userData),
                timeoutSeconds = (TIMEOUT_MS / 1000).toInt(),
            )
        }.getOrElse { "the server stopped without a usable report: ${it.message}" }
        stop()
        return AttemptResult.Failed("$label:\n$report")
    }

    /**
     * The tail of the newest files under `<user-data>/logs`, where the server writes once its
     * logging is up. Best effort: a server that dies before logging still has its console
     * output in the exception, and one that dies after it leaves this.
     */
    private fun serverLogTail(userData: File): String {
        val logs = File(userData, "logs")
        if (!logs.isDirectory) return ""
        val newest = runCatching {
            logs.walkTopDown()
                .filter { it.isFile && it.length() > 0 }
                .sortedByDescending { it.lastModified() }
                .take(3)
                .toList()
        }.getOrDefault(emptyList())
        return newest.joinToString("\n") { file ->
            val text = runCatching { file.readLines().takeLast(20).joinToString("\n") }
                .getOrDefault("(unreadable)")
            "== ${file.name}\n$text"
        }
    }

    /** The report also lands in a file, so it can be pulled off the device without adb. */
    private fun writeServerLog(report: String) {
        runCatching {
            val dir = File(context.filesDir, "logs")
            dir.mkdirs()
            File(dir, "server.log").appendText(report + "\n")
        }
    }

    private fun parseBound(line: String): Bound? =
        boundPattern.find(line)?.let {
            Bound(it.groups["host"]!!.value, it.groups["port"]!!.value.toInt())
        }

    private fun parseBoundWebUi(line: String): Bound? =
        webUiPattern.find(line)?.let {
            Bound(it.groups["host"]!!.value, it.groups["port"]!!.value.toInt())
        }

    private fun drainInBackground(r: BufferedReader, tail: ServerOutput.Tail) {
        Thread {
            try {
                var l: String?
                while (r.readLine().also { l = it } != null) {
                    val redacted = TokenManager.redact(l!!)
                    tail.add(redacted)
                    Log.i(TAG, redacted)
                }
            } catch (_: Exception) {}
        }.also { it.isDaemon = true; it.start() }
    }

    fun stop() {
        proc?.let { p ->
            try { p.destroy() } catch (_: Exception) {}
            try { p.waitFor(2, java.util.concurrent.TimeUnit.SECONDS) } catch (_: Exception) {}
            if (p.isAlive) try { p.destroyForcibly() } catch (_: Exception) {}
        }
        proc = null
        bound.set(null)
    }

    fun isAlive(): Boolean = proc?.isAlive == true

    companion object {
        const val TAG = "KodraService"
        /** First start unpacks nothing by now, but a cold tablet is slow; this is a ceiling. */
        const val TIMEOUT_MS = 60_000L
    }

    class BootstrapMissingException(msg: String) : IllegalStateException(msg)
}
