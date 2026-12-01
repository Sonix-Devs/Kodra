package dev.sonixdevs.kodra

import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Binder
import android.os.Build
import android.os.IBinder
import android.content.pm.ServiceInfo
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Foreground service that owns the local Node server and PTY tree.
 * Activity binds to get bound host/port/token for WebView.
 *
 * Stop: notification action → stopSelf() → onDestroy() kills node + releases wakeLock.
 * Reconnect: onBind returns same binder; server is not restarted on config change.
 */
class KodraService : Service() {
    private val job = SupervisorJob()
    private val scope = CoroutineScope(job + Dispatchers.IO)
    private var wakeLock: PowerManager.WakeLock? = null
    private var server: ServerProcess? = null
    private var credentials: CredentialChannel? = null
    private var presence: PresenceChannel? = null
    private var bound: ServerProcess.Bound? = null

    private val binder = LocalBinder()

    inner class LocalBinder : Binder() {
        /** Host/port once the server has bound; null while it is still starting. */
        fun bound(): ServerProcess.Bound? = bound.takeIf { server?.isAlive() == true }
    }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onCreate() {
        super.onCreate()
        wakeLock = (getSystemService(Context.POWER_SERVICE) as PowerManager)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Kodra::server")
            .apply { setReferenceCounted(false) }

        startForegroundCompat(buildNotification("Starting…", 0))

        scope.launch {
            try {
                // First launch has to verify and unpack ~260 MB; the activity draws a
                // progress screen from these broadcasts, and the notification says the
                // same thing for the case where the user backed out of the app.
                val layout = BootstrapInstaller.installIfNeeded(this@KodraService) { phase, percent ->
                    sendBroadcast(Intent(ACTION_PROGRESS).apply {
                        setPackage(packageName)
                        putExtra(EXTRA_PHASE, phase)
                        putExtra(EXTRA_PERCENT, percent)
                    })
                    startForegroundCompat(buildNotification("$phase… $percent%", 0))
                }
                // User settings must exist before the server starts: the workbench reads
                // them once at startup, and a file written afterwards would not apply.
                SettingsSeed.seedIfMissing(this@KodraService)
                val token = TokenManager.generate()
                val tf = TokenManager.writeToken(this@KodraService, token)
                val srv = ServerProcess(this@KodraService)
                server = srv
                val b = srv.start(tf, layout)
                bound = b
                // The bootstrap git must know the shared project folder before the
                // built-in Git extension starts asking it questions.
                GitBridge.configure(this@KodraService, layout)
                // The token never reaches disk, so git asks this process for it: the
                // channel is up before the workbench can run its first `git` command.
                credentials = CredentialChannel(this@KodraService).also { it.start() }
                // Presence needs no network of its own and no permission: it is a channel
                // the workbench extension writes to. It starts even when the SDK is absent,
                // so the extension can say why nothing appears on Discord.
                presence = PresenceChannel(this@KodraService).also { it.start() }
                GitCredential.install(this@KodraService, layout)
                wakeLock?.acquire(10 * 60 * 60 * 1000L /*10h*/)
                startForegroundCompat(buildNotification("Kodra is running", b.port))
                // Broadcast to Activity (if bound, it also polls)
                sendBroadcast(Intent(ACTION_READY).apply {
                    setPackage(packageName)
                    putExtra(EXTRA_PORT, b.port)
                    putExtra(EXTRA_HOST, b.host)
                })
            } catch (e: ServerProcess.BootstrapMissingException) {
                reportFailure(e)
            } catch (e: Exception) {
                reportFailure(e)
            }
        }
    }

    /**
     * Every failure is written where a report can be read and broadcast to the activity,
     * which draws it. Before this, a failed unpack or a node that cannot start left a
     * notification that said "see logs" and nothing on screen — on a device with no adb,
     * that is nowhere.
     */
    private fun reportFailure(e: Throwable) {
        Log.e(TAG, "server start failed", e)
        val detail = buildString {
            appendLine(e.message ?: e::class.java.name)
            appendLine()
            append(Log.getStackTraceString(e))
        }
        runCatching { CrashReporter.write(this, Thread.currentThread(), e) }
        startForegroundCompat(buildNotification("Start failed — open Kodra for details", 0))
        sendBroadcast(Intent(ACTION_FAILED).apply {
            setPackage(packageName)
            putExtra(EXTRA_ERROR, detail)
        })
    }

    /**
     * Android 14 requires the service type to be passed at start time for a service declared
     * with one; older versions ignore the extra. ServiceCompat handles both.
     */
    private fun startForegroundCompat(notification: Notification) {
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        } else {
            0
        }
        runCatching { ServiceCompat.startForeground(this, NOTIF_ID, notification, type) }
            .onFailure { Log.e(TAG, "startForeground failed: ${it.message}", it) }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        // Ensure foreground even if system kills and recreates (we restart server in onCreate)
        return START_STICKY
    }

    override fun onDestroy() {
        credentials?.stop()
        credentials = null
        presence?.stop()
        presence = null
        server?.stop()
        server = null
        bound = null
        if (wakeLock?.isHeld == true) wakeLock?.release()
        // Cancelling the parent job also stops an in-flight bootstrap install or a
        // server hand-shake loop; the scope must not outlive the service.
        job.cancel()
        super.onDestroy()
    }

    private fun buildNotification(text: String, port: Int): Notification {
        val openIntent = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java).apply { flags = Intent.FLAG_ACTIVITY_SINGLE_TOP },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stopIntent = PendingIntent.getService(
            this, 1,
            Intent(this, KodraService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, NotificationHelper.CHANNEL_ID)
            // A mipmap is not a valid silhouette: some ROMs draw a white square and a few
            // reject the notification outright.
            .setSmallIcon(R.drawable.ic_stat_kodra)
            .setContentTitle(getString(R.string.notification_title))
            .setContentText(if (port != 0) getString(R.string.notification_text, "127.0.0.1:$port") else text)
            .setOngoing(true)
            .setContentIntent(openIntent)
            .addAction(NotificationCompat.Action.Builder(
                android.R.drawable.ic_menu_close_clear_cancel,
                getString(R.string.notification_stop), stopIntent
            ).build())
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
    }

    companion object {
        private const val TAG = "KodraService"
        const val NOTIF_ID = 1001
        const val ACTION_READY = "dev.sonixdevs.kodra.READY"
        const val ACTION_PROGRESS = "dev.sonixdevs.kodra.PROGRESS"
        const val EXTRA_PHASE = "phase"
        const val EXTRA_PERCENT = "percent"
        const val ACTION_STOP = "dev.sonixdevs.kodra.STOP"
        const val ACTION_FAILED = "dev.sonixdevs.kodra.FAILED"
        const val EXTRA_ERROR = "error"
        const val EXTRA_HOST = "host"
        const val EXTRA_PORT = "port"

        fun start(context: Context) {
            val i = Intent(context, KodraService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) context.startForegroundService(i)
            else context.startService(i)
        }
    }
}
