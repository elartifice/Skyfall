package dev.skyfall.access

import android.animation.ValueAnimator
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.SystemClock
import android.text.TextUtils
import android.util.Log
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import dev.skyfall.R
import dev.skyfall.core.PillChrome
import dev.skyfall.core.PillLayout
import dev.skyfall.prefs.SkyfallPrefs
import dev.skyfall.runtime.OverlayUi
import dev.skyfall.runtime.SkyfallRuntime
import kotlin.math.sin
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
    private var statusView: TextView? = null
    private var transcriptView: TextView? = null
    private var stopButton: TextView? = null
    private var waveView: WaveView? = null
    private var layoutParams: WindowManager.LayoutParams? = null
    private var serviceRef: SkyfallAccessibilityService? = null
    private var sizeAnim: ValueAnimator? = null
    private var lastKey = ""
    private var lastTranscript = ""
    private var edgePx = 0
    private var minY = 0

    fun canCancel(): Boolean = root?.isShown == true && root?.isAttachedToWindow == true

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
        val colors = colors(service)
        edgePx = edge
        minY = status
        serviceRef = service

        val wave = WaveView(service).apply {
            val box = px(18)
            layoutParams = LinearLayout.LayoutParams(box, box).apply { marginEnd = px(8) }
        }
        val title = TextView(service).apply {
            setTextColor(colors.ink)
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        val stop = TextView(service).apply {
            text = service.getString(R.string.pill_stop)
            setTextColor(colors.accent)
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            minimumHeight = px(44)
            gravity = Gravity.CENTER
            setPadding(px(10), px(6), px(8), px(6))
            setOnClickListener { runtime.requestStop() }
        }
        val close = TextView(service).apply {
            text = "×"
            contentDescription = service.getString(R.string.pill_hide)
            setTextColor(colors.ink)
            textSize = 18f
            setPadding(px(6), px(2), px(8), px(2))
            setOnClickListener { runtime.dismissPill() }
        }
        val dragArea = LinearLayout(service).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(px(12), px(8), px(4), px(6))
            addView(wave)
            addView(title, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        }
        val header = LinearLayout(service).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(dragArea, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            addView(stop)
            addView(close)
        }
        val transcript = TextView(service).apply {
            setTextColor(colors.ink)
            textSize = 14f
            maxLines = PillLayout.TRANSCRIPT_LINES
            ellipsize = TextUtils.TruncateAt.START
            setPadding(px(12), 0, px(12), px(4))
            visibility = View.GONE
        }
        val cancelVoice = TextView(service).apply {
            setTextColor(colors.ink)
            textSize = 13f
            setPadding(px(12), 0, px(12), px(4))
            text = service.getString(R.string.pill_say_cancel)
            visibility = View.GONE
        }
        val body = TextView(service).apply {
            setTextColor(colors.muted)
            textSize = 12f
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            setPadding(px(12), 0, px(12), px(8))
            visibility = View.GONE
        }
        val pill = LinearLayout(service).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                cornerRadius = px(22).toFloat()
                setColor(colors.bg)
                setStroke(px(1), colors.line)
            }
            accessibilityPaneTitle = service.getString(R.string.app_name)
            addView(header)
            addView(cancelVoice)
            addView(transcript)
            addView(body)
        }
        val route = RouteBadge(pill, header, colors.bg)
        val maxW = PillLayout.maxWidth(screenW, edge)
        transcript.maxWidth = (maxW - px(24)).coerceAtLeast(px(80))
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
            val guessW = px(168).coerceAtMost(maxW)
            x = PillLayout.clampX(
                if (savedX == SkyfallPrefs.UNSET) (screenW - guessW) / 2 else savedX,
                guessW,
                screenW,
                edge,
            )
            y = if (savedY == SkyfallPrefs.UNSET) {
                PillLayout.restingY(screenH, px(44), status, edge)
            } else {
                PillLayout.clampY(savedY, px(44), screenH, status, edge)
            }
        }
        listOf(dragArea, route.view, transcript, cancelVoice, body).forEach { view ->
            view.setOnTouchListener(dragListener(service, runtime, pill, params, edge, status))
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
        statusView = body
        transcriptView = transcript
        stopButton = stop
        waveView = wave
        layoutParams = params
        val job = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        scope = job
        job.launch {
            runtime.overlay.collect { render(it, close, cancelVoice, route) }
        }
        return true
    }

    fun detach() {
        sizeAnim?.cancel()
        sizeAnim = null
        scope?.cancel()
        scope = null
        root?.let { view -> runCatching { windowManager?.removeView(view) } }
        root = null
        titleView = null
        statusView = null
        transcriptView = null
        stopButton = null
        waveView = null
        layoutParams = null
        serviceRef = null
        windowManager = null
        lastKey = ""
        lastTranscript = ""
    }

    private fun dragListener(
        service: SkyfallAccessibilityService,
        runtime: SkyfallRuntime,
        pill: View,
        params: WindowManager.LayoutParams,
        edge: Int,
        minTop: Int,
    ): View.OnTouchListener {
        val slop = android.view.ViewConfiguration.get(service).scaledTouchSlop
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
                    if (!dragging && (dx * dx + dy * dy) > slop * slop) {
                        dragging = true
                        sizeAnim?.cancel()
                    }
                    if (dragging) {
                        val width = pill.width.coerceAtLeast(1)
                        val height = pill.height.coerceAtLeast(1)
                        params.x = PillLayout.clampX(startX + dx.toInt(), width, screenW, edge)
                        params.y = PillLayout.clampY(startY + dy.toInt(), height, screenH, minTop, edge)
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

    private fun render(
        state: OverlayUi,
        closeButton: TextView,
        cancelHint: TextView,
        route: RouteBadge,
    ) {
        val view = root ?: return
        val service = serviceRef ?: return
        view.visibility = if (state.visible) View.VISIBLE else View.GONE
        val colors = colors(service)
        val hint = service.getString(R.string.listen_hint)
        waveView?.listening = state.listening
        waveView?.level = state.level
        waveView?.color = colors.accent
        val countdown = state.countdownSec
        val subtitle = state.subtitle
        val showStatus = PillChrome.showSubtitle(state.title, subtitle, hint)
        val key = "${state.visible}|${state.title}|$subtitle|$showStatus|${state.transcript}|${state.listening}|${state.busy}|$countdown|${state.voiceCancel}|${state.route}"
        if (key == lastKey) return
        val title = chipLabel(service, state.title)
        // Keep the remaining time visible even when the preview spans several lines.
        titleView?.maxLines = if (countdown != null) 2 else 1
        titleView?.text = if (countdown != null && state.title == "Countdown") {
            service.getString(R.string.pill_runs_in, countdown)
        } else title
        closeButton.visibility = if (countdown == null) View.VISIBLE else View.GONE
        cancelHint.visibility = if (state.voiceCancel) View.VISIBLE else View.GONE
        statusView?.maxLines = if (state.busy && countdown == null) 2 else 4
        statusView?.text = subtitle
        statusView?.visibility = if (showStatus) View.VISIBLE else View.GONE
        transcriptView?.text = state.transcript
        transcriptView?.visibility = if (state.transcript.isEmpty()) View.GONE else View.VISIBLE
        val density = service.resources.displayMetrics.density
        val maxW = PillLayout.maxWidth(service.resources.displayMetrics.widthPixels, edgePx)
        transcriptView?.maxWidth = (maxW - (24 * density).toInt()).coerceAtLeast((80 * density).toInt())
        stopButton?.visibility = if (state.busy || state.listening) View.VISIBLE else View.GONE
        stopButton?.text = service.getString(if (countdown == null) R.string.pill_stop else R.string.pill_cancel)
        val routeDescription = route.show(state.route, maxW)
        val spoken = buildString {
            append(titleView?.text ?: "")
            if (state.voiceCancel) append(". ").append(cancelHint.text)
            if (routeDescription != null) append(". ").append(routeDescription)
            if (state.transcript.isNotEmpty()) append(". ").append(state.transcript)
            if (showStatus) append(". ").append(subtitle)
        }
        view.contentDescription = spoken
        val animate = state.transcript != lastTranscript
        lastTranscript = state.transcript
        lastKey = key
        if (state.visible) relayout(animate)
    }

    private fun relayout(animate: Boolean) {
        val pill = root ?: return
        val params = layoutParams ?: return
        val service = serviceRef ?: return
        val screenW = service.resources.displayMetrics.widthPixels
        val screenH = service.resources.displayMetrics.heightPixels
        val maxW = PillLayout.maxWidth(screenW, edgePx).coerceAtLeast(1)
        pill.measure(
            View.MeasureSpec.makeMeasureSpec(maxW, View.MeasureSpec.AT_MOST),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )
        val targetW = pill.measuredWidth.coerceIn(1, maxW)
        val targetH = pill.measuredHeight.coerceAtLeast(1)
        val fromW = if (params.width > 0) params.width else pill.width.coerceAtLeast(targetW)
        val fromH = if (params.height > 0) params.height else pill.height.coerceAtLeast(targetH)
        sizeAnim?.cancel()
        if (!animate || fromW <= 0 || (fromW == targetW && fromH == targetH)) {
            applySize(targetW, targetH, screenW, screenH)
            return
        }
        sizeAnim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 180
            interpolator = DecelerateInterpolator()
            addUpdateListener { animator ->
                val fraction = animator.animatedFraction
                applySize(
                    (fromW + (targetW - fromW) * fraction).toInt().coerceAtLeast(1),
                    (fromH + (targetH - fromH) * fraction).toInt().coerceAtLeast(1),
                    screenW,
                    screenH,
                )
            }
            start()
        }
    }

    private fun applySize(width: Int, height: Int, screenW: Int, screenH: Int) {
        val pill = root ?: return
        val params = layoutParams ?: return
        val clampedW = width.coerceAtMost(PillLayout.maxWidth(screenW, edgePx).coerceAtLeast(1))
        val nextX = PillLayout.clampX(params.x, clampedW, screenW, edgePx)
        val nextY = PillLayout.clampY(params.y, height, screenH, minY, edgePx)
        if (params.width == clampedW && params.height == height && params.x == nextX && params.y == nextY) return
        params.width = clampedW
        params.height = height
        params.x = nextX
        params.y = nextY
        runCatching { windowManager?.updateViewLayout(pill, params) }
    }

    private fun chipLabel(service: SkyfallAccessibilityService, title: String): String {
        val id = when (PillChrome.chipKey(title)) {
            "ready" -> R.string.pill_ready
            "listening" -> R.string.pill_listening
            "working" -> R.string.pill_working
            "stopping" -> R.string.pill_stopping
            "speech" -> R.string.pill_speech
            "checking" -> R.string.pill_checking
            else -> 0
        }
        return if (id == 0) title else service.getString(id)
    }

    private fun colors(service: SkyfallAccessibilityService): PillColors {
        val night = (service.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        return if (night) {
            PillColors(
                bg = Color.parseColor("#2A2521"),
                ink = Color.parseColor("#F3EBE3"),
                muted = Color.parseColor("#C4B8AC"),
                accent = Color.parseColor("#E2947E"),
                line = Color.parseColor("#4A433C"),
            )
        } else {
            PillColors(
                bg = Color.parseColor("#FBF7F1"),
                ink = Color.parseColor("#2C2622"),
                muted = Color.parseColor("#6E655C"),
                accent = Color.parseColor("#C4654A"),
                line = Color.parseColor("#E4D9CC"),
            )
        }
    }

    private fun statusBarHeight(service: SkyfallAccessibilityService): Int {
        val id = service.resources.getIdentifier("status_bar_height", "dimen", "android")
        return if (id > 0) service.resources.getDimensionPixelSize(id) else 0
    }

    private data class PillColors(val bg: Int, val ink: Int, val muted: Int, val accent: Int, val line: Int)

    private class WaveView(context: android.content.Context) : View(context) {
        var level: Float = 0f
            set(value) {
                field = value
                invalidate()
            }
        var listening: Boolean = false
            set(value) {
                field = value
                invalidate()
            }
        var color: Int = Color.parseColor("#C4654A")
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

        override fun onDraw(canvas: Canvas) {
            paint.color = color
            if (!listening) {
                canvas.drawCircle(width / 2f, height / 2f, width * 0.22f, paint)
                return
            }
            val t = (SystemClock.uptimeMillis() % 1000L) / 1000f
            val amp = 0.28f + 0.72f * level.coerceIn(0f, 1f)
            val gap = width * 0.12f
            val barW = (width - gap * 2f) / 3f
            for (index in 0 until 3) {
                val wobble = 0.45f + 0.55f * ((sin((t + index * 0.22f) * Math.PI * 2).toFloat() + 1f) / 2f)
                val barH = height * (0.28f + 0.62f * wobble * amp)
                val left = index * (barW + gap)
                val top = (height - barH) / 2f
                canvas.drawRoundRect(left, top, left + barW, top + barH, barW / 2f, barW / 2f, paint)
            }
            postInvalidateOnAnimation()
        }
    }
}

/** The route has lower priority than the countdown and its buttons. Never display raw route IDs. */
internal class RouteBadge(
    private val pill: LinearLayout,
    private val header: LinearLayout,
    pillBackground: Int,
) {
    private val night = ColorUtils.calculateLuminance(pillBackground) < 0.5
    private val fast = Color.parseColor(if (night) "#8AE0BB" else "#145B41")
    private val local = Color.parseColor(if (night) "#B1CEFF" else "#284F95")
    private val cloud = Color.parseColor(if (night) "#DCB8FF" else "#713292")

    private fun px(dp: Int) = (dp * pill.resources.displayMetrics.density).toInt()

    val view = TextView(pill.context).apply {
        textSize = 12f
        typeface = Typeface.DEFAULT_BOLD
        setPadding(px(7), px(2), px(7), px(2))
        background = GradientDrawable().apply { cornerRadius = px(16).toFloat() }
        visibility = View.GONE
    }

    init {
        header.addView(view, 1, params(inline = true))
    }

    private fun params(inline: Boolean): LinearLayout.LayoutParams {
        val wrap = LinearLayout.LayoutParams.WRAP_CONTENT
        return LinearLayout.LayoutParams(wrap, wrap).apply {
            if (inline) {
                marginEnd = px(7)
            } else {
                marginStart = px(12)
                bottomMargin = px(4)
            }
        }
    }

    fun show(name: String?, maxWidth: Int): CharSequence? {
        val (label, description, ink) = when (name) {
            "fast" -> Triple(R.string.pill_route_fast, R.string.pill_route_fast_description, fast)
            "local" -> Triple(R.string.pill_route_local, R.string.pill_route_local_description, local)
            "gemini" -> Triple(R.string.provider_gemini, R.string.pill_route_gemini_description, cloud)
            "cloud" -> Triple(R.string.pill_route_cloud, R.string.pill_route_cloud_description, cloud)
            else -> {
                view.visibility = View.GONE
                view.text = ""
                view.contentDescription = null
                return null
            }
        }
        view.setText(label)
        view.contentDescription = view.resources.getString(description)
        view.visibility = View.VISIBLE
        view.setTextColor(ink)
        (view.background as GradientDrawable).setColor(ColorUtils.setAlphaComponent(ink, 28))

        // Measure the full translated title and controls before fitting the badge. Larger
        // fonts get a separate row instead of squeezing the countdown or Cancel button.
        val inline = view.parent === header
        val natural = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        header.measure(natural, natural)
        if (!inline) view.measure(natural, natural)
        val needed = header.measuredWidth + if (inline) 0 else view.measuredWidth + px(7)
        val fits = needed <= maxWidth
        if (fits != inline) {
            (if (inline) header else pill).removeView(view)
            (if (fits) header else pill).addView(view, 1, params(fits))
        }
        return view.contentDescription
    }
}
