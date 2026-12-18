package dev.skyfall.access

import android.accessibilityservice.AccessibilityButtonController
import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityService.GestureResultCallback
import android.accessibilityservice.GestureDescription
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.Rect
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.view.Display
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import dev.skyfall.SkyfallApp
import dev.skyfall.core.AgentAction
import dev.skyfall.core.ExecResult
import dev.skyfall.core.NodeLabels
import dev.skyfall.core.RawNode
import dev.skyfall.core.UiNode
import dev.skyfall.core.UiTreeCompactor
import dev.skyfall.runtime.SkyfallRuntime
import java.io.ByteArrayOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine

class SkyfallAccessibilityService : AccessibilityService() {
    // Gesture callbacks must not be delivered on the main looper: the agent
    // runs there, and waiting for the callback on that same thread deadlocks.
    private val gestures = HandlerThread("skyfall-gesture").also { it.start() }
    private val gestureHandler = Handler(gestures.looper)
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
        OverlayPill.detach()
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
        if (OverlayPill.attach(this, runtime)) return
        if (!retry) return
        main.postDelayed({ showPill(runtime, retry = false) }, 200)
    }

    override fun onAccessibilityEvent(event: android.view.accessibility.AccessibilityEvent?) = Unit

    override fun onInterrupt() = Unit

    fun captureTree(): List<UiNode> {
        val root = pickRoot() ?: return emptyList()
        releaseLive()
        val bag = HashMap<Int, AccessibilityNodeInfo>()
        val raw = try {
            walk(root, bag, depth = 0)
        } catch (error: Throwable) {
            bag.values.forEach { runCatching { it.recycle() } }
            bag.clear()
            throw error
        }
        val nodes = UiTreeCompactor.compact(raw)
        val used = nodes.map { it.sourceKey }.toSet()
        bag.keys.filter { it !in used }.forEach { key ->
            runCatching { bag.remove(key)?.recycle() }
        }
        liveKeys = bag
        return nodes
    }

    fun perform(action: AgentAction, nodes: List<UiNode>): ExecResult = when (action) {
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
        if (clickNode(handle)) return ExecResult(true, node.label)
        // Clock's "ALARM" label is a non-clickable child of the tab.
        var parent = handle.parent
        var hops = 0
        while (parent != null && hops++ < 8) {
            val clicked = clickNode(parent)
            val next = if (clicked) null else parent.parent
            if (!clicked) {
                val current = parent
                parent = next
                runCatching { current.recycle() }
            } else {
                runCatching { parent.recycle() }
                return ExecResult(true, node.label)
            }
        }
        // Bottom tabs often ignore ACTION_CLICK. A short tap at the node's
        // center still lands.
        if (tapAt(handle)) return ExecResult(true, node.label)
        return ExecResult(false, "tap failed: ${node.label}")
    }

    private fun tapAt(node: AccessibilityNodeInfo): Boolean {
        val rect = Rect()
        node.getBoundsInScreen(rect)
        if (rect.width() <= 0 || rect.height() <= 0) return false
        val x = rect.centerX().toFloat()
        val y = rect.centerY().toFloat()
        val path = Path().apply {
            moveTo(x, y)
            lineTo(x, y + 1f)
        }
        val stroke = GestureDescription.StrokeDescription(path, 0, 80)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        val done = CountDownLatch(1)
        var completed = false
        val accepted = dispatchGesture(
            gesture,
            object : GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) {
                    completed = true
                    done.countDown()
                }

                override fun onCancelled(gestureDescription: GestureDescription?) {
                    done.countDown()
                }
            },
            gestureHandler,
        )
        if (!accepted) return false
        done.await(1500, TimeUnit.MILLISECONDS)
        return completed
    }

    private fun clickNode(node: AccessibilityNodeInfo): Boolean =
        runCatching { node.performAction(AccessibilityNodeInfo.ACTION_CLICK) }.getOrDefault(false)

    private fun type(action: AgentAction.Type, nodes: List<UiNode>): ExecResult {
        val node = nodes.firstOrNull { it.id == action.nodeId }
            ?: return ExecResult(false, "node ${action.nodeId} is not in the tree")
        val handle = liveKeys[node.sourceKey]
            ?: return ExecResult(false, "node ${action.nodeId} is gone")
        handle.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        handle.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, action.text)
        }
        val set = handle.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        if (set && handle.refresh() && handle.text?.toString()?.contains(action.text) == true) {
            return ExecResult(true, node.label)
        }
        // Some Compose fields accept ACTION_SET_TEXT and then drop the characters.
        // A paste into the focused field is the same text the command asked for.
        val clipboard = getSystemService(ClipboardManager::class.java)
        clipboard?.setPrimaryClip(ClipData.newPlainText("skyfall", action.text))
        val pasted = handle.performAction(AccessibilityNodeInfo.ACTION_PASTE)
        return ExecResult(pasted, if (pasted) node.label else "type failed: ${node.label}")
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
        val exactPackage = matches.firstOrNull { it.activityInfo.packageName.equals(query, ignoreCase = true) }
        val exactLabel = matches.firstOrNull { it.loadLabel(packageManager).toString().equals(query, ignoreCase = true) }
        val contained = matches
            .filter { it.loadLabel(packageManager).toString().contains(query, ignoreCase = true) }
            .minByOrNull { it.loadLabel(packageManager).length }
        val chosen = exactPackage ?: exactLabel ?: contained
            ?: return ExecResult(false, "no app named $query")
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
        awaitedUntilMs = android.os.SystemClock.uptimeMillis() + 8_000L
    }

    private fun awaitedPkg(): String? {
        val pkg = awaitedPackage ?: return null
        if (android.os.SystemClock.uptimeMillis() > awaitedUntilMs) {
            awaitedPackage = null
            return null
        }
        return pkg
    }

    /**
     * The status pill keeps focus, so [rootInActiveWindow] stays on Skyfall after
     * openApp. Read the application window, and for a few seconds after openApp
     * wait for that package instead of walking our own tree.
     */
    private fun pickRoot(): AccessibilityNodeInfo? {
        val own = packageName.orEmpty()
        val waitingFor = awaitedPkg()
        val listed = runCatching { windows }.getOrNull().orEmpty()
            .filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
            .sortedByDescending { it.layer }
        data class Opened(val root: AccessibilityNodeInfo, val pkg: String)
        val opened = ArrayList<Opened>()
        for (window in listed) {
            // Rooting our own window is slow, and it cannot contain the app we just opened.
            if (waitingFor != null && window.title?.toString() == getString(dev.skyfall.R.string.app_name)) continue
            val root = window.root ?: continue
            val pkg = root.packageName?.toString().orEmpty()
            if (pkg.isEmpty() || (waitingFor != null && pkg == own)) {
                runCatching { root.recycle() }
                continue
            }
            opened += Opened(root, pkg)
        }
        val wanted = waitingFor?.let { pkg -> opened.firstOrNull { it.pkg == pkg } }
        val top = opened.firstOrNull()
        val chosen = when {
            wanted != null -> wanted
            waitingFor != null -> null
            else -> top
        }
        opened.forEach { if (it.root !== chosen?.root) runCatching { it.root.recycle() } }
        if (chosen != null) return chosen.root
        if (waitingFor != null) return null
        return rootInActiveWindow
    }

    private fun walk(info: AccessibilityNodeInfo, bag: MutableMap<Int, AccessibilityNodeInfo>, depth: Int): RawNode {
        val key = bag.size
        bag[key] = info
        val children = ArrayList<RawNode>()
        if (depth < 30 && bag.size < 400) {
            for (index in 0 until info.childCount) {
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
            text = text,
            contentDescription = description,
            clickable = info.isClickable,
            editable = info.isEditable,
            scrollable = info.isScrollable,
            visible = info.isVisibleToUser,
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
