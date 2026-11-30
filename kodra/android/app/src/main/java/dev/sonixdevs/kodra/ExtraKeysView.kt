package dev.sonixdevs.kodra

import android.content.Context
import android.util.AttributeSet
import android.view.KeyEvent
import android.webkit.WebView
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import com.google.android.material.button.MaterialButton

/**
 * Extra-keys row (Esc, Tab, Ctrl, Alt, arrows) above the soft keyboard.
 *
 * Stage 6 acceptance: long-press context menus, pinch zoom, extra-keys row,
 * hardware shortcuts, IME composition, edge-to-edge/cutouts, keyboard-driven resize.
 *
 * This view is inflated as an overlay above `MainActivity`'s WebView and sends
 * synthetic `KeyEvent`s to the WebView's `dispatchKeyEvent`. Ctrl/Alt are sticky
 * modifiers (toggle) — next key is sent with META_CTRL_ON / META_ALT_ON.
 *
 * Keys are synthesised with [KeyEvent] and dispatched to the WebView, so a hardware
 * keyboard and this row take the same path through the workbench keybinding service.
 */
class ExtraKeysView @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null
) : HorizontalScrollView(context, attrs) {

    private var ctrlHeld = false
    private var altHeld = false
    private var webView: WebView? = null

    private val row = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        isBaselineAligned = false
    }

    init {
        isHorizontalScrollBarEnabled = false
        addView(row)
        addKey("Esc", KeyEvent.KEYCODE_ESCAPE)
        addKey("Tab", KeyEvent.KEYCODE_TAB)
        addToggle("Ctrl") { ctrlHeld = !ctrlHeld; it.isSelected = ctrlHeld }
        addToggle("Alt") { altHeld = !altHeld; it.isSelected = altHeld }
        addKey("←", KeyEvent.KEYCODE_DPAD_LEFT)
        addKey("↓", KeyEvent.KEYCODE_DPAD_DOWN)
        addKey("↑", KeyEvent.KEYCODE_DPAD_UP)
        addKey("→", KeyEvent.KEYCODE_DPAD_RIGHT)
        addKey("Home", KeyEvent.KEYCODE_MOVE_HOME)
        addKey("End", KeyEvent.KEYCODE_MOVE_END)
        addKey("PgUp", KeyEvent.KEYCODE_PAGE_UP)
        addKey("PgDn", KeyEvent.KEYCODE_PAGE_DOWN)
        // Secondary click has no button on a phone; the owner's mapping is long-press.
        // A dedicated key exists too, because a long-press on a key that also types is
        // easy to miss and impossible to repeat reliably.
        addKey("☰", 0)
    }

    fun attach(webView: WebView) { this.webView = webView }

    /**
     * Phone and tablet differ in one thing only: how much of the row fits.
     *
     * A phone's row scrolls horizontally, and its keys are small enough that the eight
     * most-used ones are reachable with one thumb. A tablet has the width for every key at
     * a comfortable size, so the row stops scrolling and the keys grow — a 44 dp key on a
     * 10-inch screen is a miss waiting to happen.
     */
    fun applyScreenClass(tablet: Boolean) {
        isFillViewport = tablet
        isHorizontalScrollBarEnabled = false
        val height = (if (tablet) 56 else 44).dp
        val textSize = if (tablet) 16f else 13f
        for (i in 0 until row.childCount) (row.getChildAt(i) as? MaterialButton)?.let { key ->
            key.layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, height
            ).apply { marginEnd = (if (tablet) 6 else 3).dp }
            key.textSize = textSize
            key.minimumWidth = (if (tablet) 64 else 44).dp
        }
    }

    private val Int.dp: Int get() = (this * resources.displayMetrics.density).toInt()

    private fun addKey(label: String, keyCode: Int) {
        row.addView(MaterialButton(context).apply {
            text = label
            setOnLongClickListener {
                // Long-press anywhere in the row is the secondary click (see the class
                // comment); it is a contextmenu event, not a modifier combination,
                // because that is what both the editor and the terminal listen for.
                sendContextMenu()
                true
            }
            setOnClickListener {
                if (keyCode == 0) return@setOnClickListener sendContextMenu()
                sendKey(keyCode)
                // Ctrl/Alt are one-shot sticky — clear after next key
                if (ctrlHeld || altHeld) { ctrlHeld = false; altHeld = false; updateToggles() }
            }
        })
    }

    private fun addToggle(label: String, onClick: (MaterialButton) -> Unit) {
        row.addView(MaterialButton(context).apply {
            text = label
            setOnClickListener { onClick(this) }
        })
    }

    private fun updateToggles() {
        for (i in 0 until row.childCount) (row.getChildAt(i) as? MaterialButton)?.let {
            if (it.text == "Ctrl") it.isSelected = ctrlHeld
            if (it.text == "Alt") it.isSelected = altHeld
        }
    }

    /**
     * Dispatches a real `contextmenu` MouseEvent at the centre of the focused element.
     * This is what a long-press on a desktop is; WebView has no API that produces one.
     */
    private fun sendContextMenu() {
        val wv = webView ?: return
        wv.requestFocus()
        wv.evaluateJavascript(
            """(function(){
                 var t = document.activeElement || document.body;
                 var r = t.getBoundingClientRect ? t.getBoundingClientRect()
                         : {left: innerWidth/2, top: innerHeight/2, width: 0, height: 0};
                 var x = r.left + r.width/2, y = r.top + r.height/2;
                 var target = (document.elementFromPoint ? document.elementFromPoint(x, y) : null) || t;
                 target.dispatchEvent(new MouseEvent('contextmenu', {
                   bubbles: true, cancelable: true, clientX: x, clientY: y,
                   button: 2, buttons: 2, view: window
                 }));
               })()""".trimIndent(),
            null
        )
    }

    private fun sendKey(keyCode: Int) {
        val wv = webView ?: return
        wv.requestFocus()
        val meta = (if (ctrlHeld) KeyEvent.META_CTRL_ON else 0) or
                (if (altHeld) KeyEvent.META_ALT_ON else 0)
        val down = KeyEvent(0, 0, KeyEvent.ACTION_DOWN, keyCode, 0, meta)
        val up = KeyEvent(0, 0, KeyEvent.ACTION_UP, keyCode, 0, meta)
        wv.dispatchKeyEvent(down)
        wv.dispatchKeyEvent(up)
    }
}
