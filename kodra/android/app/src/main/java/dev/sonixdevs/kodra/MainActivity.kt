package dev.sonixdevs.kodra

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
import android.content.ServiceConnection
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.util.Log
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature

/**
 * Single-Activity, full-screen WebView. No Electron — it renders the browser workbench
 * served by the local REH-web server on `http://127.0.0.1:<port>/?tkn=<token>`.
 *
 * Origin lock: only the loopback host may load in the WebView; every other navigation
 * is handed to an Android Intent (browser/mail/etc.) and never rendered in-app.
 *
 * The WebMessageListener is registered with the *exact* origin the server bound to, and it
 * is registered immediately before `loadUrl` rather than in `onCreate`: the port is only
 * known once the server has bound, and `http://127.0.0.1:*` — the first version — is not a
 * legal origin rule at all. The provider rejects a port wildcard with
 * `IllegalArgumentException` from `WebViewCompat.addWebMessageListener`, which kills the app
 * during startup.
 *
 * Immersive mode defaults to on (see [SETTINGS_PREFS]); the setting is read here so a
 * change in [SettingsActivity] applies on the next launch.
 */
class MainActivity : AppCompatActivity() {
    private var webView: WebView? = null
    private var rootView: FrameLayout? = null
    private var localBinder: KodraService.LocalBinder? = null
    private var loadAttempted = false

    /** First-run screen: shown until the workbench has painted once. */
    private var progressOverlay: View? = null
    private var progressLabel: TextView? = null
    private var progressBar: ProgressBar? = null

    /** Error/crash screen; replaces the progress overlay when something has gone wrong. */
    private var errorOverlay: View? = null

    private val progressReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action != KodraService.ACTION_PROGRESS) return
            showProgress(
                intent.getStringExtra(KodraService.EXTRA_PHASE) ?: "starting",
                intent.getIntExtra(KodraService.EXTRA_PERCENT, 0),
            )
        }
    }

    private val readyReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action != KodraService.ACTION_READY) return
            maybeLoad()
        }
    }

    private val failedReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action != KodraService.ACTION_FAILED) return
            showErrorScreen(
                getString(R.string.err_start_title),
                intent.getStringExtra(KodraService.EXTRA_ERROR) ?: "The server did not start.",
            )
        }
    }

    private lateinit var filePicker: FilePickerBridge
    private lateinit var permissionHandler: PermissionHandler
    private lateinit var workbenchBridge: WorkbenchBridge

    private val serviceConn = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            localBinder = binder as? KodraService.LocalBinder
            maybeLoad()
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            localBinder = null
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        filePicker = FilePickerBridge(this)
        permissionHandler = PermissionHandler(this)

        WindowCompat.setDecorFitsSystemWindows(window, false)

        val web = WebView(this).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            // The workbench must reach only its own loopback origin; file:// and
            // content:// access would widen that to the whole device.
            settings.allowFileAccess = false
            settings.allowContentAccess = false
            settings.mediaPlaybackRequiresUserGesture = false
            // Pinch zoom is a device requirement (the workbench is dense on a phone), and
            // the on-screen zoom buttons are not: touch gestures only.
            settings.setSupportZoom(true)
            settings.builtInZoomControls = true
            settings.displayZoomControls = false
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
            }
            if (BuildConfig.ENABLE_WEBVIEW_DEBUGGING) {
                WebView.setWebContentsDebuggingEnabled(true)
            }
            webViewClient = KodraWebClient()
        }
        webView = web
        workbenchBridge = WorkbenchBridge(this, web, filePicker)

        // smallestScreenWidthDp is the stable measure here: it does not change on rotation,
        // so a folding phone does not get a second extra-keys layout mid-session.
        val tablet = resources.configuration.smallestScreenWidthDp >= 600
        val extraKeys = ExtraKeysView(this).also {
            it.attach(web)
            it.applyScreenClass(tablet)
        }

        val container = FrameLayout(this).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            addView(
                web,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT
                )
            )
            addView(
                extraKeys,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { gravity = Gravity.BOTTOM }
            )
            addView(buildProgressOverlay(), FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            ))
        }
        rootView = container
        setContentView(container)

        val immersive = getSharedPreferences(SETTINGS_PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_IMMERSIVE, true)
        InsetsBridge.apply(this, web, immersive)

        // The previous run may have died before it could tell anyone why. That report is more
        // useful on screen than in a file the user cannot reach.
        CrashReporter.lastCrash(this)?.let { report ->
            showErrorScreen(
                getString(R.string.err_crash_title),
                report + "\n\n" + getString(R.string.err_crash_hint),
            )
        }

        permissionHandler.requestNotificationPermission()
        permissionHandler.requestAllFilesAccess()

        try {
            KodraService.start(this)
            bindService(Intent(this, KodraService::class.java), serviceConn, Context.BIND_AUTO_CREATE)
        } catch (e: Exception) {
            // startForegroundService on a device that forbids the launch throws here; saying
            // so beats a black screen.
            showErrorScreen(getString(R.string.err_start_title), Log.getStackTraceString(e))
        }

        // The server needs a moment to bind; the binder callback normally wins the race.
        web.postDelayed({ maybeLoad() }, LOAD_RETRY_MS)
        web.postDelayed({ maybeLoad() }, LOAD_RETRY_SLOW_MS)
    }

    override fun onStart() {
        super.onStart()
        // The service may already be mid-install when the activity appears, so bind to its
        // progress stream rather than relying on having seen the first broadcast.
        registerReceiverCompat(progressReceiver, KodraService.ACTION_PROGRESS)
        registerReceiverCompat(readyReceiver, KodraService.ACTION_READY)
        registerReceiverCompat(failedReceiver, KodraService.ACTION_FAILED)
        if (webView?.url == null) maybeLoad()
    }

    /** RECEIVER_NOT_EXPORTED is required from 34 and only exists from 33. */
    private fun registerReceiverCompat(receiver: BroadcastReceiver, action: String) {
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                registerReceiver(receiver, IntentFilter(action), Context.RECEIVER_NOT_EXPORTED)
            } else {
                @Suppress("UnspecifiedRegisterReceiverFlag")
                registerReceiver(receiver, IntentFilter(action))
            }
        }.onFailure { Log.w(TAG, "receiver $action not registered: ${it.message}") }
    }

    override fun onResume() {
        super.onResume()
        if (errorOverlay?.visibility != View.VISIBLE) {
            showProgress("starting server", progressBar?.progress ?: 0)
        }
    }

    override fun onStop() {
        runCatching { unregisterReceiver(progressReceiver) }
        runCatching { unregisterReceiver(readyReceiver) }
        runCatching { unregisterReceiver(failedReceiver) }
        super.onStop()
    }

    /**
     * The overlay is a plain view rather than a dialog so it cannot be dismissed: on a
     * blank first launch there is nothing behind it to interact with, and the click that
     * dismisses a dialog is exactly the click that reaches the WebView before it is ready.
     */
    private fun buildProgressOverlay(): View {
        val text = TextView(this).apply {
            setTextColor(Color.WHITE)
            textSize = 15f
            text = getString(R.string.progress_preparing)
        }
        val bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progress = 0
        }
        progressLabel = text
        progressBar = bar
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#1F1F1F"))
            setPadding(64, 64, 64, 64)
            gravity = Gravity.CENTER
            addView(text, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            addView(bar, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = 24 })
        }
        progressOverlay = box
        return box
    }

    private fun showProgress(phase: String, percent: Int) {
        if (errorOverlay?.visibility == View.VISIBLE) return
        progressBar?.progress = percent.coerceIn(0, 100)
        progressLabel?.text = getString(R.string.progress_phase, phase, percent.coerceIn(0, 100))
        progressOverlay?.visibility = View.VISIBLE
    }

    private fun hideProgress() {
        progressOverlay?.visibility = View.GONE
    }

    /**
     * The plain, readable failure screen: the reason as text, a Copy button (a tablet with no
     * adb gets its report out by pasting it somewhere), and a way back to the workbench.
     */
    private fun showErrorScreen(title: String, detail: String) {
        val container = rootView ?: return
        errorOverlay?.let { container.removeView(it) }

        val heading = TextView(this).apply {
            setTextColor(Color.WHITE)
            textSize = 18f
            text = title
            setPadding(0, 0, 0, 24)
        }
        val body = TextView(this).apply {
            setTextColor(Color.parseColor("#DDDDDD"))
            textSize = 12f
            typeface = Typeface.MONOSPACE
            text = detail.ifBlank { getString(R.string.err_payload_not_runnable) }
            setTextIsSelectable(true)
        }
        val scroll = ScrollView(this).apply {
            addView(body, ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        val copy = Button(this).apply {
            text = getString(R.string.err_copy)
            setOnClickListener {
                ClipboardBridge.writeText(this@MainActivity, "$title\n\n$detail")
                Toast.makeText(this@MainActivity, getString(R.string.err_copied), Toast.LENGTH_SHORT).show()
            }
        }
        val dismiss = Button(this).apply {
            text = getString(R.string.err_continue)
            setOnClickListener {
                errorOverlay?.visibility = View.GONE
                // The report has been seen; keeping it would resurface on every launch.
                CrashReporter.clear(this@MainActivity)
                maybeLoad()
            }
        }
        val buttons = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(copy, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(dismiss, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#1F1F1F"))
            setPadding(48, 96, 48, 48)
            addView(heading, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            addView(scroll, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
            addView(buttons, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = 24 })
        }
        container.addView(box, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        errorOverlay = box
        errorOverlay?.visibility = View.VISIBLE
        hideProgress()
    }

    /**
     * Registers the WebMessageListener for the origin the server actually bound to, then
     * loads the page. Registration happens before `loadUrl` — a listener added afterwards
     * does not see the page's first messages, and the workbench posts its handshake on load.
     */
    private fun maybeLoad() {
        val view = webView ?: return
        if (loadAttempted) return
        val bound = localBinder?.bound() ?: return
        val token = TokenManager.readToken(this) ?: return
        loadAttempted = true

        val origin = OriginRule.forLoopback(bound.host, bound.port)
        workbenchBridge.allowedOrigins = setOf(origin)
        registerMessageListener(view, origin)

        val url = "$origin/?tkn=${Uri.encode(token)}"
        Log.i(TAG, "loading ${TokenManager.redact(url)}")
        view.loadUrl(url)
    }

    private fun registerMessageListener(view: WebView, origin: String) {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
            Log.w(TAG, "WEB_MESSAGE_LISTENER unsupported; the Kodra bridge stays unavailable")
            return
        }
        // The exact origin first: it is the rule the bridge validates against anyway, and a
        // current provider accepts an IP literal with an explicit port. An older provider
        // that refuses it gets "*", which registers the listener without widening anything —
        // [WorkbenchBridge] then drops every message whose sourceOrigin is not this origin.
        val exact = runCatching {
            WebViewCompat.addWebMessageListener(
                view,
                KodraBridgeWhiteList.CHANNEL,
                setOf(origin),
                workbenchBridge.listener(),
            )
        }
        if (exact.isSuccess) return

        Log.w(TAG, "origin rule '$origin' rejected (${exact.exceptionOrNull()?.message}); falling back to *")
        runCatching {
            WebViewCompat.addWebMessageListener(
                view,
                KodraBridgeWhiteList.CHANNEL,
                setOf("*"),
                workbenchBridge.listener(),
            )
        }.onFailure {
            Log.e(TAG, "web message listener not registered: ${it.message}")
            showErrorScreen(getString(R.string.err_start_title), Log.getStackTraceString(it))
        }
    }

    override fun onDestroy() {
        runCatching { unbindService(serviceConn) }
        webView?.destroy()
        webView = null
        super.onDestroy()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (keyCode == KeyEvent.KEYCODE_BACK && webView?.canGoBack() == true) {
            webView?.goBack()
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    inner class KodraWebClient : WebViewClient() {
        override fun onPageFinished(view: WebView, url: String?) {
            // Only the workbench itself clears the overlay; an error page keeps it hidden
            // too, because the terminal is unusable either way and the toast explains why.
            hideProgress()
        }

        @SuppressLint("QueryPermissionsNeeded")
        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
            val url = request.url
            // Loopback is the workbench itself; blob:/data: are generated by it.
            if (url.host == LOOPBACK_HOST || url.host == "localhost") return false
            if (url.scheme == "blob" || url.scheme == "data") return false
            openExternally(url)
            return true
        }

        override fun onReceivedError(
            view: WebView,
            request: WebResourceRequest,
            error: WebResourceError
        ) {
            // Only the top-level document matters here; sub-resource failures are the
            // workbench's business and must not replace the page with a toast.
            if (!request.isForMainFrame) return
            Log.e(TAG, "workbench failed to load: ${error.description}")
            showErrorScreen(
                getString(R.string.err_start_title),
                getString(R.string.err_server_unreachable, error.description) + "\n\n" +
                    getString(R.string.err_payload_not_runnable),
            )
        }

        private fun openExternally(url: Uri) {
            runCatching {
                startActivity(Intent(Intent.ACTION_VIEW, url).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }.onFailure {
                Toast.makeText(
                    this@MainActivity,
                    getString(R.string.err_no_browser, url.toString()),
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
    }

    companion object {
        const val LOOPBACK_HOST = "127.0.0.1"
        const val SETTINGS_PREFS = "kodra_settings"
        const val KEY_IMMERSIVE = "immersive"
        private const val TAG = "KodraMain"
        private const val LOAD_RETRY_MS = 1200L
        /** First run unpacks ~260 MB; the retry has to outlast it. */
        private const val LOAD_RETRY_SLOW_MS = 45_000L
    }
}
