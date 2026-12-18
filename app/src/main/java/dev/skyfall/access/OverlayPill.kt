package dev.skyfall.access

import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.util.Log
import android.view.Gravity
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import dev.skyfall.runtime.OverlayUi
import dev.skyfall.runtime.SkyfallRuntime
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

object OverlayPill {
    private const val TAG = "Skyfall"
    private var scope: CoroutineScope? = null
    private var windowManager: WindowManager? = null
    private var root: LinearLayout? = null
    private var titleView: TextView? = null
    private var bodyView: TextView? = null
    private var stopButton: Button? = null

    /** @return false when the accessibility window token is not ready yet. */
    fun attach(service: SkyfallAccessibilityService, runtime: SkyfallRuntime): Boolean {
        detach()
        val manager = service.getSystemService(WindowManager::class.java)
        val density = service.resources.displayMetrics.density
        fun px(dp: Int) = (dp * density).toInt()

        val title = TextView(service).apply {
            setTextColor(Color.parseColor("#1C1B19"))
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
        }
        val body = TextView(service).apply {
            setTextColor(Color.parseColor("#5C574E"))
            textSize = 12f
        }
        val stop = Button(service).apply {
            text = "Stop"
            isAllCaps = false
            setOnClickListener { runtime.requestStop() }
        }
        val pill = LinearLayout(service).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(px(14), px(8), px(8), px(8))
            background = GradientDrawable().apply {
                cornerRadius = px(22).toFloat()
                setColor(Color.parseColor("#F7F6F3"))
                setStroke(px(1), Color.parseColor("#D9D3C7"))
            }
            addView(LinearLayout(service).apply {
                orientation = LinearLayout.VERTICAL
                addView(title)
                addView(body)
            }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            addView(stop)
        }
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            // Touches still land on Stop/Cancel. Keys stay with the app underneath,
            // so a typed command is not swallowed by the pill.
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = px(28)
            width = (service.resources.displayMetrics.widthPixels * 0.92f).toInt()
        }
        try {
            manager.addView(pill, params)
        } catch (error: WindowManager.BadTokenException) {
            Log.w(TAG, "status pill token not ready", error)
            return false
        }
        windowManager = manager
        root = pill
        titleView = title
        bodyView = body
        stopButton = stop
        val job = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        scope = job
        job.launch {
            runtime.overlay.collect { render(it) }
        }
        return true
    }

    fun detach() {
        scope?.cancel()
        scope = null
        root?.let { view -> runCatching { windowManager?.removeView(view) } }
        root = null
        titleView = null
        bodyView = null
        stopButton = null
        windowManager = null
    }

    private fun render(state: OverlayUi) {
        val view = root ?: return
        view.visibility = if (state.visible) android.view.View.VISIBLE else android.view.View.GONE
        titleView?.text = state.title
        val countdown = state.countdownSec
        bodyView?.text = if (countdown == null) state.subtitle else "${state.subtitle}  ·  ${countdown}s"
        stopButton?.text = if (countdown == null) "Stop" else "Cancel"
    }
}
