package dev.skyfall.access

import android.accessibilityservice.AccessibilityButtonController
import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Path
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Display
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import dev.skyfall.SkyfallApp
import dev.skyfall.core.AgentAction
import dev.skyfall.core.AppRoutes
import dev.skyfall.core.ExecResult
import dev.skyfall.core.NodeLabels
import dev.skyfall.core.RawNode
import dev.skyfall.core.UiNode
import dev.skyfall.core.UiTreeCompactor
import dev.skyfall.runtime.SkyfallRuntime
import java.io.ByteArrayOutputStream
import kotlin.coroutines.resume
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine

class SkyfallAccessibilityService : AccessibilityService() {
    private val pill = OverlayPill()
    private var liveKeys = mapOf<Int, AccessibilityNodeInfo>()
    private var connected = false
    private val main = Handler(Looper.getMainLooper())
    private var awaitedPackage: String? = null
    private var awaitedUntilMs = 0L
    private var buttonCallback: AccessibilityButtonController.AccessibilityButtonCallback? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        connected = true
        val runtime = SkyfallApp.from(this).runtime
        runtime.attachService(this)
        registerAccessibilityButton()
        // The accessibility window token is published after this callback returns.
        // Adding the pill inline throws BadTokenException and the system kills the service.
        main.post { showPill(runtime, retry = true) }
    }

    override fun onDestroy() {
        connected = false
        buttonCallback?.let { callback ->
            runCatching { accessibilityButtonController.unregisterAccessibilityButtonCallback(callback) }
        }
        buttonCallback = null
        main.removeCallbacksAndMessages(null)
        pill.detach()
        SkyfallApp.from(this).runtime.detachService(this)
        releaseLive()
        super.onDestroy()
    }

    private fun registerAccessibilityButton() {
        val callback = object : AccessibilityButtonController.AccessibilityButtonCallback() {
            override fun onClicked(controller: AccessibilityButtonController) {
                SkyfallApp.from(this@SkyfallAccessibilityService).runtime.onAccessibilityButton()
            }
        }
        buttonCallback = callback
        accessibilityButtonController.registerAccessibilityButtonCallback(callback, main)
    }

    private fun showPill(runtime: SkyfallRuntime, retry: Boolean) {
        if (!connected) return
        if (pill.attach(this, runtime)) return
        if (!retry) return
        main.postDelayed({ showPill(runtime, retry = false) }, 200)
    }

    override fun onAccessibilityEvent(event: android.view.accessibility.AccessibilityEvent?) = Unit

    override fun onInterrupt() = Unit

    fun canCancel(): Boolean = connected && pill.canCancel()

    fun keyboardUp(): Boolean = windows.any { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }

    fun captureTree(): List<UiNode> {
        releaseLive()
        val root = pickRoot() ?: return emptyList()
        val bag = HashMap<Int, AccessibilityNodeInfo>()
        val raw = try {
            walk(root, bag, depth = 0)
        } catch (error: Throwable) {
            bag.values.forEach { runCatching { it.recycle() } }
            bag.clear()
            throw error
        }
        val nodes = UiTreeCompactor.compact(raw, maxNodes = 400)
        val used = nodes.map { it.sourceKey }.toSet()
        bag.keys.filter { it !in used }.forEach { key ->
            runCatching { bag.remove(key)?.recycle() }
        }
        liveKeys = bag
        return nodes
    }

    suspend fun perform(action: AgentAction, nodes: List<UiNode>): ExecResult = when (action) {
        is AgentAction.Tap -> tap(action, nodes)
        is AgentAction.Type -> type(action, nodes)
        is AgentAction.Scroll -> scroll(action)
        is AgentAction.Back -> {
            val ok = performGlobalAction(GLOBAL_ACTION_BACK)
            ExecResult(ok, if (ok) "back" else "back failed")
        }
        is AgentAction.OpenApp -> openApp(action.name)
        is AgentAction.OpenSettings -> openSettings(action.intentAction)
        is AgentAction.Answer -> ExecResult(action.text.isNotBlank(), action.text)
    }

    suspend fun captureJpeg(): ByteArray? = suspendCancellableCoroutine { continuation ->
        takeScreenshot(
            Display.DEFAULT_DISPLAY,
            mainExecutor,
            object : TakeScreenshotCallback {
                override fun onSuccess(screenshot: ScreenshotResult) {
                    val bytes = runCatching { encode(screenshot) }.getOrNull()
                    if (continuation.isActive) continuation.resume(bytes)
                }

                override fun onFailure(errorCode: Int) {
                    if (continuation.isActive) continuation.resume(null)
                }
            },
        )
    }

    private fun tap(action: AgentAction.Tap, nodes: List<UiNode>): ExecResult {
        val node = nodes.firstOrNull { it.id == action.nodeId }
            ?: return ExecResult(false, "node ${action.nodeId} is not in the tree")
        val handle = liveKeys[node.sourceKey]
            ?: return ExecResult(false, "node ${action.nodeId} is gone")
        if (!node.clickable || !handle.isEnabled || !handle.isVisibleToUser) return ExecResult(false, "not clickable")
        val ok = handle.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        return ExecResult(ok, if (ok) node.label else "tap failed")
    }

    private suspend fun type(action: AgentAction.Type, nodes: List<UiNode>): ExecResult {
        val node = nodes.singleOrNull { it.id == action.nodeId && it.editable }
            ?: return ExecResult(false, "not an editor")
        val handle = liveKeys[node.sourceKey] ?: return ExecResult(false, "field gone")
        if (!handle.refresh() || !handle.isEnabled || !handle.isVisibleToUser || !handle.isEditable || handle.isPassword) {
            return ExecResult(false, "field unavailable")
        }
        // Clicking a focused editor can toggle the IME and replace the node. Set text once.
        if (!handle.isFocused) handle.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, action.text)
        }
        if (!handle.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) {
            return ExecResult(false, "field rejected text")
        }
        repeat(5) {
            if (handle.refresh() && !handle.isShowingHintText && handle.text?.toString() == action.text) {
                return ExecResult(true, "text verified")
            }
            delay(60)
        }
        return ExecResult(false, "text not verified")
    }

    private fun scroll(action: AgentAction.Scroll): ExecResult {
        val forward = action.direction != "up"
        val target = liveKeys.values.firstOrNull { it.isScrollable }
        if (target != null) {
            val id = if (forward) {
                AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
            } else {
                AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
            }
            if (target.performAction(id)) return ExecResult(true, action.direction)
        }
        val metrics = resources.displayMetrics
        val x = metrics.widthPixels / 2f
        val startY = metrics.heightPixels * if (forward) 0.72f else 0.32f
        val endY = metrics.heightPixels * if (forward) 0.32f else 0.72f
        val path = Path().apply {
            moveTo(x, startY)
            lineTo(x, endY)
        }
        val stroke = GestureDescription.StrokeDescription(path, 0, 280)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        val ok = dispatchGesture(gesture, null, null)
        return ExecResult(ok, if (ok) action.direction else "scroll failed")
    }

    private fun openApp(name: String): ExecResult {
        val query = name.trim()
        val main = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val matches = packageManager.queryIntentActivities(main, 0)
        val pkg = when (query.lowercase()) {
            "x", "twitter" -> AppRoutes.X
            "whatsapp" -> AppRoutes.WHATSAPP
            "clock" -> "com.google.android.deskclock"
            else -> query
        }
        val chosen = matches.firstOrNull { it.activityInfo.packageName.equals(pkg, ignoreCase = true) }
            ?: matches.singleOrNull { it.loadLabel(packageManager).toString().equals(query, ignoreCase = true) }
            ?: return ExecResult(false, "no unique app named $query")
        val launch = Intent(Intent.ACTION_MAIN).apply {
            addCategory(Intent.CATEGORY_LAUNCHER)
            setClassName(chosen.activityInfo.packageName, chosen.activityInfo.name)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return try {
            startActivity(launch)
            noteOpened(chosen.activityInfo.packageName)
            ExecResult(true, chosen.loadLabel(packageManager).toString())
        } catch (error: Throwable) {
            ExecResult(false, error.message ?: "open failed")
        }
    }

    private fun openSettings(intentAction: String): ExecResult {
        val launch = Intent(intentAction).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return try {
            startActivity(launch)
            ExecResult(true, intentAction)
        } catch (error: Throwable) {
            ExecResult(false, error.message ?: "settings intent failed")
        }
    }

    private fun noteOpened(pkg: String) {
        awaitedPackage = pkg
        awaitedUntilMs = android.os.SystemClock.uptimeMillis() + 2_000L
    }

    private fun awaitedPkg(): String? {
        val pkg = awaitedPackage ?: return null
        if (android.os.SystemClock.uptimeMillis() > awaitedUntilMs) {
            awaitedPackage = null
            return null
        }
        return pkg
    }

    // Never use an underlying window just because it matches a previous launch.
    private fun pickRoot(): AccessibilityNodeInfo? {
        val waitingFor = awaitedPkg()
        val top = runCatching { windows }.getOrNull().orEmpty()
            .filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
            .maxByOrNull { it.layer }
        val root = if (top != null) top.root else rootInActiveWindow
        if (root == null) return null
        if (waitingFor != null && root.packageName?.toString() != waitingFor) {
            root.recycle()
            return null
        }
        awaitedPackage = null
        return root
    }

    private fun walk(info: AccessibilityNodeInfo, bag: MutableMap<Int, AccessibilityNodeInfo>, depth: Int): RawNode {
        val key = bag.size
        bag[key] = info
        val children = ArrayList<RawNode>()
        if (depth < 30 && bag.size < 400) {
            for (index in 0 until info.childCount) {
                if (bag.size >= 400) break
                val child = info.getChild(index) ?: continue
                children += walk(child, bag, depth + 1)
            }
        }
        val (text, description) = NodeLabels.textAndDescription(
            text = info.text?.toString().orEmpty(),
            contentDescription = info.contentDescription?.toString().orEmpty(),
            tooltip = info.tooltipText?.toString().orEmpty(),
            hint = info.hintText?.toString().orEmpty(),
        )
        return RawNode(
            sourceKey = key,
            className = info.className?.toString().orEmpty(),
            text = if (info.isEditable) info.text?.toString().orEmpty() else text,
            contentDescription = description,
            clickable = info.isClickable && info.isEnabled,
            editable = info.isEditable && info.isEnabled,
            scrollable = info.isScrollable && info.isEnabled,
            visible = info.isVisibleToUser && !info.isPassword,
            viewId = info.viewIdResourceName.orEmpty().substringAfterLast('/'),
            focused = info.isFocused,
            selected = info.isSelected,
            windowId = info.windowId,
            packageName = info.packageName?.toString().orEmpty(),
            children = children,
        )
    }

    private fun encode(screenshot: ScreenshotResult): ByteArray {
        val buffer = screenshot.hardwareBuffer
        try {
            val hardware = Bitmap.wrapHardwareBuffer(buffer, screenshot.colorSpace) ?: return ByteArray(0)
            val software = hardware.copy(Bitmap.Config.ARGB_8888, false)
            val scaled = scale(software)
            val stream = ByteArrayOutputStream()
            scaled.compress(Bitmap.CompressFormat.JPEG, 70, stream)
            if (scaled !== software) scaled.recycle()
            software.recycle()
            hardware.recycle()
            return stream.toByteArray()
        } finally {
            buffer.close()
        }
    }

    private fun scale(source: Bitmap): Bitmap {
        val maxWidth = 768
        if (source.width <= maxWidth) return source
        val height = (source.height * (maxWidth.toFloat() / source.width)).toInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(source, maxWidth, height, true)
    }

    private fun releaseLive() {
        liveKeys.values.forEach { runCatching { it.recycle() } }
        liveKeys = emptyMap()
    }
}
