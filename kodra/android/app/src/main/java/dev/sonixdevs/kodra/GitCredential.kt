package dev.sonixdevs.kodra

import android.content.Context
import android.util.Log
import java.io.File

/**
 * Installs the `git` credential helper that talks to [CredentialChannel].
 *
 * Why a helper at all: `git clone` of a private repository has to authenticate without a
 * terminal and without the token touching disk. Git's credential protocol is the only
 * supported way in, so the helper is a client of the loopback channel — the node script
 * below is ~20 lines because the prefix has no curl and git cannot speak HTTP itself.
 *
 * Two files are written into the prefix:
 *   $PREFIX/libexec/kodra/git-credential.js  the client
 *   $PREFIX/bin/git-credential-kodra         the program git invokes (helper name "kodra")
 */
object GitCredential {
    private const val TAG = "KodraCredentials"
    private const val HELPER_NAME = "git-credential-kodra"

    private val CLIENT_JS = """
        // Kodra git credential client. Reads the loopback port and the launch secret the
        // app wrote into the prefix (both 0600, app-private), asks the channel for the
        // token, and prints it in git's credential-helper format.
        const fs = require('fs');
        const net = require('net');
        const etc = process.env.KODRA_CRED_ETC;
        function read(name) { return fs.readFileSync(etc + '/' + name, 'utf8').trim(); }
        const op = process.argv[2] || 'get';
        let port;
        try { port = parseInt(read('credential-port'), 10); } catch (e) { process.exit(0); }
        const sock = net.connect(port, '127.0.0.1', () => sock.write(op + '\n' + read('credential-secret') + '\n'));
        let out = '';
        sock.on('data', (d) => { out += d; });
        sock.on('end', () => { if (out.startsWith('username=')) process.stdout.write(out); });
        sock.on('error', () => process.exit(0));
    """.trimIndent()

    /**
     * Writes the helper and points git at it. Idempotent: the files are rewritten on every
     * start so a runtime upgrade cannot leave a stale path behind.
     */
    fun install(context: Context, layout: BootstrapInstaller.Layout) {
        val node = File(layout.prefix, "bin/node")
        if (!node.canExecute()) {
            Log.i(TAG, "no node in the prefix yet; credential helper not installed")
            return
        }
        val libexec = File(layout.prefix, "libexec/kodra").apply { mkdirs() }
        val client = File(libexec, "git-credential.js").apply { writeText(CLIENT_JS + "\n") }
        client.setReadable(true, true)

        val helper = File(layout.prefix, "bin/$HELPER_NAME")
        helper.writeText(
            """
            #!/usr/bin/env bash
            # Written by Kodra. Asks the app for the GitHub token over loopback; the token
            # itself is never on disk. Do not edit: this file is rewritten on every start.
            export KODRA_CRED_ETC="${'$'}{PREFIX:-${layout.prefix.absolutePath}}/etc/kodra"
            exec "${node.absolutePath}" "${client.absolutePath}" "${'$'}@"
            """.trimIndent() + "\n"
        )
        helper.setExecutable(true, false)
        helper.setReadable(true, false)

        gitConfig(layout, "credential.helper", HELPER_NAME)
        Log.i(TAG, "credential helper installed at ${helper.absolutePath}")
    }

    private fun gitConfig(layout: BootstrapInstaller.Layout, key: String, value: String) {
        val git = File(layout.prefix, "bin/git")
        if (!git.canExecute()) return
        runCatching {
            ProcessBuilder(git.absolutePath, "config", "--global", "--replace-all", key, value)
                .apply {
                    environment()["HOME"] = layout.home.absolutePath
                    environment()["PREFIX"] = layout.prefix.absolutePath
                    environment()["PATH"] = "${layout.prefix.absolutePath}/bin"
                }
                .redirectErrorStream(true)
                .start()
                .waitFor()
        }.onFailure { Log.w(TAG, "git config $key failed: ${it.message}") }
    }
}
