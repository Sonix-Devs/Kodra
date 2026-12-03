package dev.sonixdevs.kodra

import android.app.Application
import android.os.Build

/** App-scoped init — notification channel, strict-mode in debug, etc. */
class KodraApp : Application() {
    override fun onCreate() {
        super.onCreate()
        // Before anything else: a failure in the first-run unpack happens long before the
        // activity can draw, and that is exactly the crash that needs to survive as a file.
        CrashReporter.install(this)
        NotificationHelper.createChannel(this)
        // Keep WebView init off main-thread if needed; defer to MainActivity.
        if (BuildConfig.DEBUG) {
            // Enable StrictMode for file-URI leaks during dev only.
            // Keep disabled in release (false positive on WebView).
        }
    }
}
