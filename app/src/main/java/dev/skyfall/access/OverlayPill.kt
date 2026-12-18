package dev.skyfall.access

import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.util.Log
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import dev.skyfall.core.PillLayout
import dev.skyfall.prefs.SkyfallPrefs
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
    private var stopButton: TextView? = null

    /** @return false when the accessibility window token is not ready yet. */
    fun attach(service: SkyfallAccessibilityService, runtime: SkyfallRuntime): Boolean {
        detach()
        val manager = service.getSystemService(WindowManager::class.java)
        val density = service.resources.displayMetrics.density
        fun px(dp: Int) = (dp * density).toInt()
        val screenW = service.resources.displayMetrics.widthPixels
        val screenH = service.resources.displayMetrics.heightPixels
        val edge = px(48)
        val status = statusBarHeight(service).coerceAtLeast(px(24))

        val title = TextView(service).apply {
            setTextColor(Color.parseColor("#1C1B19"))
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            text = "Idle"
            maxWidth = px(200)
        }
        val body = TextView(service).apply {
            setTextColor(Color.parseColor("#5C574E"))
            textSize = 12f
            maxWidth = px(200)
            text = "CPU"
        }
        val stop = TextView(service).apply {
            text = "Stop"
            setTextColor(Color.parseColor("#0F6E6B"))
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            setPadding(px(12), px(8), px(8), px(8))
            setOnClickListener { runtime.requestStop() }
        }
        val close = TextView(service).apply {
            text = "×"
            contentDescription = "Hide Skyfall"
            setTextColor(Color.parseColor("#1C1B19"))
            textSize = 18f
            setPadding(px(8), px(4), px(10), px(4))
            setOnClickListener { runtime.dismissPill() }
        }
        val textColumn = LinearLayout(service).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(12), px(8), px(4), px(8))
            addView(title)
            addView(body)
        }
        val pill = LinearLayout(service).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = GradientDrawable().apply {
                cornerRadius = px(20).toFloat()
                setColor(Color.parseColor("#F7F6F3"))
                setStroke(px(1), Color.parseColor("#D9D3C7"))
            }
            accessibilityPaneTitle = "Skyfall"
            addView(textColumn)
            addView(stop)
            addView(close)
        }
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            // Not focusable, so a completed back gesture is not delivered here.
            // Not touch-modal, so touches outside this small chip reach the app.
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_NEVER
            val savedX = runtime.prefs.pillX
            val savedY = runtime.prefs.pillY
            val guessW = px(220)
            x = PillLayout.clampX(
                if (savedX == SkyfallPrefs.UNSET) (screenW - guessW) / 2 else savedX,
                guessW,
                screenW,
                edge,
            )
            y = PillLayout.clampY(
                if (savedY == SkyfallPrefs.UNSET) status + px(8) else savedY,
                px(48),
                screenH,
                status,
                edge,
            )
        }
        textColumn.setOnTouchListener(dragListener(service, runtime, pill, params, px(48), status))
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

    private fun dragListener(
        service: SkyfallAccessibilityService,
        runtime: SkyfallRuntime,
        pill: View,
        params: WindowManager.LayoutParams,
        edge: Int,
        minY: Int,
    ): View.OnTouchListener {
        val slop = ViewConfiguration.get(service).scaledTouchSlop
        var downRawX = 0f
        var downRawY = 0f
        var startX = 0
        var startY = 0
        var dragging = false
        return View.OnTouchListener { _, event ->
            val screenW = service.resources.displayMetrics.widthPixels
            val screenH = service.resources.displayMetrics.heightPixels
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    dragging = false
                    downRawX = event.rawX
                    downRawY = event.rawY
                    startX = params.x
                    startY = params.y
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downRawX
                    val dy = event.rawY - downRawY
                    if (!dragging && (dx * dx + dy * dy) > slop * slop) dragging = true
                    if (dragging) {
                        val width = pill.width.coerceAtLeast(1)
                        val height = pill.height.coerceAtLeast(1)
                        params.x = PillLayout.clampX(startX + dx.toInt(), width, screenW, edge)
                        params.y = PillLayout.clampY(startY + dy.toInt(), height, screenH, minY, edge)
                        runCatching { windowManager?.updateViewLayout(pill, params) }
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (dragging) {
                        runtime.prefs.pillX = params.x
                        runtime.prefs.pillY = params.y
                    } else {
                        runtime.onAccessibilityButton()
                    }
                    true
                }
                else -> false
            }
        }
    }

    private fun render(state: OverlayUi) {
        val view = root ?: return
        view.visibility = if (state.visible) View.VISIBLE else View.GONE
        val title = state.title.ifBlank { "Skyfall" }
        titleView?.text = title
        val countdown = state.countdownSec
        val body = if (countdown == null) state.subtitle else "${state.subtitle}  ·  ${countdown}s"
        bodyView?.text = body
        view.contentDescription = "$title. $body"
        stopButton?.text = if (countdown == null) "Stop" else "Cancel"
    }

    private fun statusBarHeight(service: SkyfallAccessibilityService): Int {
        val id = service.resources.getIdentifier("status_bar_height", "dimen", "android")
        return if (id > 0) service.resources.getDimensionPixelSize(id) else 0
    }
}
