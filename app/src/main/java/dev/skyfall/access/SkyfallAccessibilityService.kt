package dev.skyfall.access

import android.accessibilityservice.AccessibilityButtonController
import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.Rect
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Display
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import dev.skyfall.SkyfallApp
import dev.skyfall.core.AgentAction
import dev.skyfall.core.AppEntry
import dev.skyfall.core.AppIndex
import dev.skyfall.core.Bounds
import dev.skyfall.core.ExecResult
import dev.skyfall.core.NodeLabels
import dev.skyfall.core.RawNode
import dev.skyfall.core.Screen
import dev.skyfall.core.UiNode
import dev.skyfall.core.UiTreeCompactor
import dev.skyfall.runtime.SkyfallRuntime
import java.io.ByteArrayOutputStream
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine

class SkyfallAccessibilityService : AccessibilityService() {
    private var liveKeys = mapOf<Int, AccessibilityNodeInfo>()
    private var stamp = 0L
    @Volatile
    private var appCache: List<AppEntry> = emptyList()
    @Volatile
    private var appCacheAtMs = 0L
    @Volatile
    private var appsLoading = false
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
        refreshApps()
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

    /**
     * One look at the foreground app. Every call invalidates the node handles of
     * the call before it, and [perform] refuses a [Screen] that is not the newest.
     */
    fun observe(): Screen {
        releaseLive()
        stamp++
        val root = pickRoot() ?: return Screen(emptyList(), stamp = stamp)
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
        val size = runCatching { getSystemService(WindowManager::class.java).currentWindowMetrics.bounds }.getOrNull()
        val keyboardUp = runCatching { windows }.getOrNull().orEmpty()
            .any { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }
        return Screen(
            nodes = nodes,
            packageName = raw.packageName,
            appLabel = appLabel(raw.packageName),
            keyboardUp = keyboardUp,
            width = size?.width() ?: 0,
            height = size?.height() ?: 0,
            stamp = stamp,
            raw = raw,
        )
    }

    /** Launcher apps, read once off the main thread. Loading 150 labels takes long enough to notice. */
    fun apps(): List<AppEntry> {
        val cached = appCache
        if (cached.isEmpty()) return loadApps().also { store(it) }
        if (android.os.SystemClock.uptimeMillis() - appCacheAtMs > APP_CACHE_MS) refreshApps()
        return cached
    }

    private fun refreshApps() {
        if (appsLoading) return
        appsLoading = true
        Thread({
            runCatching { store(loadApps()) }
            appsLoading = false
        }, "skyfall-apps").start()
    }

    private fun store(apps: List<AppEntry>) {
        appCache = apps
        appCacheAtMs = android.os.SystemClock.uptimeMillis()
    }

    private fun loadApps(): List<AppEntry> {
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        return packageManager.queryIntentActivities(launcher, 0).map { info ->
            AppEntry(
                label = info.loadLabel(packageManager).toString(),
                packageName = info.activityInfo.packageName,
                activityName = info.activityInfo.name,
            )
        }
    }

    private fun appLabel(pkg: String): String {
        if (pkg.isEmpty()) return ""
        appCache.firstOrNull { it.packageName == pkg }?.let { return it.label }
        return runCatching {
            packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString()
        }.getOrDefault("")
    }

    fun perform(action: AgentAction, screen: Screen): ExecResult {
        val needsNode = action is AgentAction.Tap || action is AgentAction.Type
        if (needsNode && screen.stamp != stamp) return ExecResult(false, "the screen changed before the action")
        return when (action) {
            is AgentAction.Tap -> tap(action, screen.nodes)
            is AgentAction.TapPoint -> {
                val ok = tapAt(action.x, action.y)
                ExecResult(ok, if (ok) "${action.x}, ${action.y}" else "tap failed")
            }
            is AgentAction.Type -> type(action, screen.nodes)
            is AgentAction.Scroll -> scroll(action)
            is AgentAction.Back -> {
                val ok = performGlobalAction(GLOBAL_ACTION_BACK)
                ExecResult(ok, if (ok) "back" else "back failed")
            }
            is AgentAction.OpenApp -> openApp(action.name)
            is AgentAction.OpenSettings -> openSettings(action.intentAction)
            is AgentAction.Answer -> ExecResult(action.text.isNotBlank(), action.text)
        }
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
        val name = node.title.ifBlank { node.label }
        if (clickNode(handle)) return ExecResult(true, name)
        // Clock's "ALARM" label is a non-clickable child of the tab.
        var parent = handle.parent
        var hops = 0
        while (parent != null && hops++ < 8) {
            val clicked = clickNode(parent)
            val next = if (clicked) null else parent.parent
            runCatching { parent.recycle() }
            if (clicked) return ExecResult(true, name)
            parent = next
        }
        // Some custom views accept touches but not the click action.
        val bounds = node.bounds
        if (bounds != null && tapAt(bounds.centerX, bounds.centerY)) return ExecResult(true, name)
        return ExecResult(false, "tap failed: $name")
    }

    private fun clickNode(node: AccessibilityNodeInfo): Boolean =
        runCatching { node.performAction(AccessibilityNodeInfo.ACTION_CLICK) }.getOrDefault(false)

    private fun tapAt(x: Int, y: Int): Boolean {
        val path = Path().apply { moveTo(x.toFloat(), y.toFloat()) }
        val stroke = GestureDescription.StrokeDescription(path, 0, 60)
        return runCatching {
            dispatchGesture(GestureDescription.Builder().addStroke(stroke).build(), null, null)
        }.getOrDefault(false)
    }

    /**
     * Sets the field's text, then reads the field back. An app can accept the
     * action and still show nothing, and a step that reports "typed" must mean
     * the words are in the field.
     */
    private fun type(action: AgentAction.Type, nodes: List<UiNode>): ExecResult {
        val node = nodes.firstOrNull { it.id == action.nodeId }
            ?: return ExecResult(false, "node ${action.nodeId} is not in the tree")
        if (!node.editable) return ExecResult(false, "node ${action.nodeId} is not a text field")
        val handle = liveKeys[node.sourceKey]
            ?: return ExecResult(false, "node ${action.nodeId} is gone")
        val name = node.title.ifBlank { "field" }
        handle.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        handle.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, action.text)
        }
        if (!handle.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) {
            return ExecResult(false, "type failed: $name")
        }
        val shown = if (runCatching { handle.refresh() }.getOrDefault(false)) handle.text?.toString() else null
        val landed = shown == null || handle.isPassword || action.text.isBlank() ||
            shown.contains(action.text.trim(), ignoreCase = true)
        return if (landed) ExecResult(true, name) else ExecResult(false, "the text did not appear in $name")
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
        val chosen = AppIndex.find(name, apps())?.app
            ?: return ExecResult(false, "no app named ${name.trim()}")
        val launch = Intent(Intent.ACTION_MAIN).apply {
            addCategory(Intent.CATEGORY_LAUNCHER)
            setClassName(chosen.packageName, chosen.activityName)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return try {
            startActivity(launch)
            noteOpened(chosen.packageName)
            ExecResult(true, chosen.label)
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
        if (depth < 40 && bag.size < MAX_RAW_NODES) {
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
            viewId = info.viewIdResourceName.orEmpty(),
            bounds = Rect().also { info.getBoundsInScreen(it) }.let { Bounds(it.left, it.top, it.right, it.bottom) },
            selected = info.isSelected,
            focused = info.isFocused,
            checked = if (info.isCheckable) info.isChecked else null,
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

    private companion object {
        /** Enough for a busy feed. The old limit of 400 could end before the bottom bar. */
        const val MAX_RAW_NODES = 1_000
        const val APP_CACHE_MS = 60_000L
    }
}
