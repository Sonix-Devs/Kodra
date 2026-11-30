package dev.sonixdevs.kodra

import android.content.Context
import android.util.Log
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.SecureRandom

/**
 * Hands the signed-in GitHub token to `git` without ever writing it to disk.
 *
 * The token lives only as Keystore-protected ciphertext ([GithubAuth]), and a shell script
 * cannot open the Keystore. So the credential helper is a *client*: it connects to this
 * process over loopback, proves it read a random secret file (0600, app-private, rewritten
 * every launch), and gets the credential. Nothing outside the app UID can read the secret,
 * and the token is never in a file, an environment variable or a command line.
 *
 * Protocol is line-based and deliberately dumb — a helper that needs a parser is a helper
 * that breaks on a device:
 *
 *   client: "get\n<secret>\n"   (or "store\n…" / "erase\n…", answered with "ok\n")
 *   server: "username=<u>\npassword=<p>\n"  or  "error <reason>\n"
 *
 * The workbench's own `github` authentication provider needs the token as a value rather
 * than as a git credential, and needs to be able to start a sign-in. Two more operations
 * exist for it, gated by the same secret:
 *
 *   "token\n<secret>\n"   → "token=<t>\n"                 (raw access token)
 *   "signin\n<secret>\n"  → "status=started\n"            (starts the Device Flow)
 *   "signedin\n<secret>\n" → "status=signedin|signedout\n"
 *
 * Returning the token over this channel is not a widening of the trust boundary: anything
 * that can read the secret — a terminal in the workbench, the extension host, the
 * credential helper — runs as the app's UID and could already extract the token by running
 * the helper. Withholding it from the extension host would only mean no extension could
 * ever make an authenticated GitHub API call.
 */
class CredentialChannel(private val context: Context) {
    private var socket: ServerSocket? = null
    private var thread: Thread? = null

    private val etcDir: File get() = File(BootstrapInstaller.layout(context).prefix, "etc/kodra")
    fun portFile() = File(etcDir, "credential-port")
    fun secretFile() = File(etcDir, "credential-secret")

    /** Binds on loopback, publishes the port and the secret, accepts until [stop]. */
    fun start(): Int {
        etcDir.mkdirs()
        val server = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        socket = server
        val secret = ByteArray(32).also { SecureRandom().nextBytes(it) }
            .joinToString("") { "%02x".format(it) }
        secretFile().apply {
            writeText(secret + "\n")
            setReadable(false, false); setReadable(true, true)
            setWritable(false, false); setWritable(true, true)
        }
        portFile().writeText("${server.localPort}\n")
        thread = Thread({ acceptLoop(server, secret) }, "kodra-credentials").apply {
            isDaemon = true
            start()
        }
        Log.i(TAG, "credential channel on 127.0.0.1:${server.localPort}")
        return server.localPort
    }

    private fun acceptLoop(server: ServerSocket, secret: String) {
        while (!server.isClosed) {
            val client = try {
                server.accept()
            } catch (e: Exception) {
                return
            }
            Thread { serve(client, secret) }.also { it.isDaemon = true }.start()
        }
    }

    private fun serve(client: Socket, secret: String) {
        client.use { socket ->
            socket.soTimeout = 5000
            val reader = BufferedReader(InputStreamReader(socket.getInputStream(), Charsets.UTF_8))
            val writer = OutputStreamWriter(socket.getOutputStream(), Charsets.UTF_8)
            val op = reader.readLine()?.trim().orEmpty()
            val offered = reader.readLine()?.trim().orEmpty()
            when {
                offered != secret -> writer.write("error bad secret\n")
                op == "erase" -> {
                    GithubAuth.clearToken(context)
                    writer.write("ok\n")
                }
                op == "store" -> writer.write("ok\n")
                op == "token" -> {
                    val token = GithubAuth.loadToken(context)
                    writer.write(if (token == null) "error no token: sign in to GitHub in Kodra\n" else "token=$token\n")
                }
                op == "signedin" -> writer.write(
                    if (GithubAuth.loadToken(context) != null) "status=signedin\n" else "status=signedout\n"
                )
                op == "signin" -> {
                    val clientId = GithubAuth.getClientId(context)
                    if (clientId == null) {
                        writer.write("error no GitHub OAuth client id: set github.oauth.clientId and rebuild\n")
                    } else {
                        DeviceAuthFlow.start(context, clientId)
                        writer.write("status=started\n")
                    }
                }
                op == "get" -> {
                    val token = GithubAuth.loadToken(context)
                    writer.write(
                        if (token == null) "error no token: sign in to GitHub in Kodra\n"
                        else "username=x-access-token\npassword=$token\n"
                    )
                }
                else -> writer.write("error unknown operation\n")
            }
            writer.flush()
        }
    }

    fun stop() {
        runCatching { socket?.close() }
        socket = null
        thread = null
        runCatching { portFile().delete() }
        runCatching { secretFile().delete() }
    }

    companion object {
        const val TAG = "KodraCredentials"
    }
}
