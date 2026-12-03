package dev.sonixdevs.kodra

import android.content.Context
import android.util.Log
import org.json.JSONObject

/**
 * Discord Rich Presence, as far as it can be built without the owner's application id and
 * `discord_partner_sdk.aar`.
 *
 * The transport the desktop extension uses is a local Discord IPC socket, opened by
 * `discord-rpc` inside the extension host. There is no such socket on Android, so the
 * extension talks to this class over the same kind of authenticated loopback channel the
 * git credential helper uses ([PresenceChannel] publishes the port and the secret), and this
 * class is the only thing that touches the SDK.
 *
 * The SDK is loaded *by reflection* rather than linked: the AAR is not in the repository, and
 * a build that cannot compile without it would be a build nobody can run. When the AAR is
 * dropped into `kodra/android/app/libs/`, [sdkAvailable] turns true, the classes resolve, and
 * the same call sites drive the real client. Until then every call is remembered as the last
 * activity and reported as `unavailable` — which is exactly what the extension needs to show
 * "Discord presence is not available in this build".
 *
 * The pieces that stay blocked on the owner:
 *   * `discord_partner_sdk.aar` — the Social SDK, not redistributable by this fork
 *   * the Discord application id — `discord.applicationId` in `local.properties`, injected
 *     as `BuildConfig.DISCORD_APPLICATION_ID`
 */
object DiscordPresence {
    private const val TAG = "KodraDiscord"

    /** Set by the channel while a payload is live, so a late client can replay it. */
    @Volatile
    var lastActivity: JSONObject? = null
        private set

    @Volatile
    var connected: Boolean = false
        private set

    /** The SDK's client class, resolved once. Null means "AAR not in this build". */
    private val sdkClient: Class<*>? by lazy { runCatching { Class.forName(SDK_CLIENT) }.getOrNull() }

    private var client: Any? = null

    fun sdkAvailable(): Boolean = sdkClient != null

    fun applicationId(context: Context): String? =
        BuildConfig.DISCORD_APPLICATION_ID.takeIf { it.isNotEmpty() }

    /** True when both halves the owner has to supply are present. */
    fun configured(context: Context): Boolean = sdkAvailable() && applicationId(context) != null

    /**
     * Applies an activity. The payload is the same shape the desktop extension sends:
     * details, state, timestamps, a large image key and its text, and an optional small image.
     */
    fun setActivity(context: Context, payload: JSONObject): JSONObject {
        lastActivity = payload
        if (!configured(context)) {
            return status(context)
        }
        return runCatching {
            ensureClient(context)
            // Same field names as the Social SDK's Activity builder; reflection keeps this
            // file compilable without the AAR.
            val activity = Class.forName(SDK_ACTIVITY).getDeclaredConstructor().newInstance()
            activity::class.java.getMethod("setDetails", String::class.java)
                .invoke(activity, payload.optString("details", "").take(128))
            activity::class.java.getMethod("setState", String::class.java)
                .invoke(activity, payload.optString("state", "").take(128))
            payload.optLong("startTimestamp", 0L).takeIf { it > 0 }?.let { start ->
                activity::class.java.getMethod("setStartTimestamp", Long::class.javaPrimitiveType)
                    .invoke(activity, start)
            }
            payload.optString("largeImageKey", "").takeIf { it.isNotEmpty() }?.let { key ->
                activity::class.java.getMethod("setLargeImage", String::class.java).invoke(activity, key)
                Class.forName(SDK_ASSETS).getMethod("setLargeText", String::class.java)
                    .invoke(null, payload.optString("largeImageText", ""))
            }
            val clientClass = sdkClient!!
            clientClass.getMethod("updateActivity", Class.forName(SDK_ACTIVITY))
                .invoke(client, activity)
            connected = true
            status(context)
        }.getOrElse { e ->
            Log.w(TAG, "activity update failed: ${e.javaClass.simpleName}: ${e.message}")
            connected = false
            JSONObject(status(context).toString()).put("error", e.message ?: e.javaClass.simpleName)
        }
    }

    fun clearActivity(context: Context): JSONObject {
        lastActivity = null
        if (connected && sdkClient != null) {
            runCatching {
                sdkClient!!.getMethod("clearActivity").invoke(client)
            }.onFailure { Log.w(TAG, "clearActivity failed: ${it.message}") }
        }
        connected = false
        return status(context)
    }

    /** What the extension needs to tell the user why nothing is showing up. */
    fun status(context: Context): JSONObject = JSONObject().apply {
        put("sdk", if (sdkAvailable()) "present" else "missing")
        put("applicationId", applicationId(context) ?: "missing")
        put("connected", connected)
        put("running", lastActivity != null)
        if (!sdkAvailable()) put("reason", "discord_partner_sdk.aar is not in this build")
        else if (applicationId(context) == null) put("reason", "discord.applicationId is not configured")
    }

    private fun ensureClient(context: Context) {
        if (client != null) return
        val id = applicationId(context) ?: error("no application id")
        client = sdkClient!!.getMethod("create", String::class.java, Context::class.java)
            .invoke(null, id, context.applicationContext)
        connected = true
    }

    // Names as published by the Discord Social SDK; kept as strings so a version bump is a
    // one-line change and a missing AAR is not a compile error.
    private const val SDK_CLIENT = "com.discord.socialsdk.DiscordClient"
    private const val SDK_ACTIVITY = "com.discord.socialsdk.Activity"
    private const val SDK_ASSETS = "com.discord.socialsdk.ActivityAssets"
}
