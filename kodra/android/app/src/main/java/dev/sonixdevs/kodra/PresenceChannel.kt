package dev.sonixdevs.kodra

import android.content.Context
import android.util.Log
import org.json.JSONObject
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.SecureRandom

/**
 * The loopback channel the Discord presence extension talks to.
 *
 * Same shape and same guarantees as [CredentialChannel]: a port and a 32-byte secret in
 * files that only the app's UID can read, one request per connection, a line-based reply.
 * The difference is the payloads, which are JSON because an activity has nested fields and
 * a line-oriented format would need its own escaping.
 *
 * Protocol:
 *
 *   request:  "<op> <secret> <json>"     or  "<op> <secret>"
 *   reply:    "ok <json>"                or  "error <reason>"
 *
 * Ops: `set` (activity), `clear`, `status`.
 */
class PresenceChannel(private val context: Context) {
    private var socket: ServerSocket? = null
    private var thread: Thread? = null

    private val etcDir: File get() = File(BootstrapInstaller.layout(context).prefix, "etc/kodra")
    fun portFile() = File(etcDir, "presence-port")
    fun secretFile() = File(etcDir, "presence-secret")

    fun start(): Int {
        etcDir.mkdirs()
        val server = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        socket = server
        val secret = ByteArray(32).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }
        secretFile().apply {
            writeText(secret + "\n")
            setReadable(false, false); setReadable(true, true)
            setWritable(false, false); setWritable(true, true)
        }
        portFile().writeText("${server.localPort}\n")
        thread = Thread({ acceptLoop(server, secret) }, "kodra-presence").apply {
            isDaemon = true
            start()
        }
        Log.i(TAG, "presence channel on 127.0.0.1:${server.localPort}")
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
            val line = reader.readLine().orEmpty()
            val op = line.substringBefore(' ').trim()
            val rest = line.substringAfter(' ', "").trim()
            val offered = rest.substringBefore(' ').trim()
            val json = rest.substringAfter(' ', "").trim()
            when {
                offered != secret -> writer.write("error bad secret\n")
                op == "status" -> writer.write("ok ${DiscordPresence.status(context)}\n")
                op == "clear" -> writer.write("ok ${DiscordPresence.clearActivity(context)}\n")
                op == "set" -> {
                    val payload = runCatching { JSONObject(json) }.getOrNull()
                        ?: return@use writer.write("error malformed activity\n").also { writer.flush() }
                    writer.write("ok ${DiscordPresence.setActivity(context, payload)}\n")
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
        const val TAG = "KodraPresence"
    }
}
