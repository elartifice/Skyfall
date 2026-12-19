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
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.net.Uri
import android.provider.AlarmClock
import android.provider.CalendarContract
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import androidx.core.net.toUri
import dev.skyfall.SkyfallApp
import dev.skyfall.core.AgentAction
import dev.skyfall.core.CalendarDraft
import dev.skyfall.core.AppHints
import dev.skyfall.core.Bounds
import dev.skyfall.core.ChatTargets
import dev.skyfall.core.WhatsAppComposer
import dev.skyfall.core.WhatsAppSearch
import dev.skyfall.core.ExecResult
import dev.skyfall.core.NodeLabels
import dev.skyfall.core.ManualScreens
import dev.skyfall.core.NodeRebind
import dev.skyfall.core.RawNode
import dev.skyfall.core.ScreenHeader
import dev.skyfall.core.ScreenSnap
import dev.skyfall.core.UiNode
import dev.skyfall.core.UiTreeCompactor
import dev.skyfall.core.WriteActionSafeguard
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
    private var manualPackage: String? = null
    private var observedWindow: Int? = null
    private var protectedWindow = false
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

    private var inspectedNodes = 0
    private var treeLimited = false
    private var observedPackage = ""

    fun captureScreen(): ScreenSnap {
        val nodes = captureTree()
        manualPackage?.let { return ScreenSnap(emptyList(), ScreenHeader(packageName = it, manual = true)) }
        if (observedWindow == null) return ScreenSnap(emptyList(), ScreenHeader(windowUnavailable = true))
        return ScreenSnap(nodes, headerFor(nodes))
    }

    fun captureTree(): List<UiNode> {
        releaseLive()
        observedWindow = null
        inspectedNodes = 0
        treeLimited = false
        observedPackage = ""
        manualPackage = null
        protectedWindow = false
        // Discard cached descendants from before the app transition or cancel window.
        if (Build.VERSION.SDK_INT >= 33) clearCache()
        val root = pickRoot() ?: return emptyList()
        val pkg = root.packageName.toString()
        val own = pkg == packageName
        // Only the debug-only test scenario exposes this native EditText.
        val testForm = own && (applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0 &&
            root.findAccessibilityNodeInfosByViewId("$packageName:id/type_target").isNotEmpty()
        if (ManualScreens.isSystemPrompt(pkg) || own && !testForm) {
            manualPackage = pkg
            protectedWindow = true
            return emptyList()
        }
        val bag = HashMap<Int, AccessibilityNodeInfo>()
        val raw = try {
            walk(root, bag, depth = 0)
        } catch (error: Throwable) {
            bag.values.forEach { runCatching { it.recycle() } }
            bag.clear()
            throw error
        }
        inspectedNodes = bag.size
        observedPackage = pkg
        // Check for truncation separately from the traversal guard. The retained set keeps
        // the most useful controls and cannot be treated as an exhaustive list.
        val nodes = UiTreeCompactor.compact(raw, onTrim = { treeLimited = true })
        val used = nodes.map { it.sourceKey }.toSet()
        bag.keys.filter { it !in used }.forEach { key ->
            runCatching { bag.remove(key)?.recycle() }
        }
        observedWindow = root.windowId
        liveKeys = bag
        if (pkg == "com.whatsapp" && !treeLimited) {
            val field = WhatsAppComposer.entry(nodes)
            val handle = field?.let { bag[it.sourceKey] }
            if (handle != null && !handle.isPassword && !handle.isShowingHintText) {
                return WhatsAppComposer.capture(nodes, handle.editorState())
            }
        }
        return nodes
    }

    fun perform(action: AgentAction, nodes: List<UiNode>): ExecResult {
        if (action is AgentAction.Scroll || action is AgentAction.Back || action is AgentAction.Home) {
            captureTree()
            if (manualPackage != null || observedWindow == null) return ExecResult(false, ManualScreens.MESSAGE)
        }
        val (ready, tree) = if (action is AgentAction.Tap || action is AgentAction.Type) {
            val fresh = captureTree()
            val same = NodeRebind.align(action, nodes, fresh)
                ?: return ExecResult(false, "The screen or draft changed. Please try again.")
            same to fresh
        } else {
            action to nodes
        }
        return when (ready) {
            is AgentAction.Tap -> tap(ready, tree)
            is AgentAction.Type -> type(ready, tree)
            is AgentAction.Scroll -> scroll(ready)
            is AgentAction.Back -> {
                val ok = performGlobalAction(GLOBAL_ACTION_BACK)
                ExecResult(ok, if (ok) "back" else "back failed")
            }
            is AgentAction.OpenApp -> openApp(ready.name)
            is AgentAction.OpenPage -> openPage(ready.page)
            is AgentAction.SearchMaps -> searchMaps(ready.query)
            is AgentAction.ComposeEvent -> composeEvent(ready.event)
            is AgentAction.OpenSettings -> openSettings(ready.intentAction)
            is AgentAction.Answer -> ExecResult(ready.text.isNotBlank(), ready.text)
            is AgentAction.Done -> ExecResult(true, "done")
            is AgentAction.Home -> {
                val ok = performGlobalAction(GLOBAL_ACTION_HOME)
                ExecResult(ok, if (ok) "home" else "home failed")
            }
        }
    }

    suspend fun captureJpeg(): ByteArray? = suspendCancellableCoroutine { continuation ->
        // Earlier Android releases can only capture the entire display, including unrelated apps.
        if (Build.VERSION.SDK_INT < 34) {
            continuation.resume(null)
            return@suspendCancellableCoroutine
        }
        val root = pickRoot()
        val target = root?.windowId
        val own = root?.packageName?.toString() == packageName
        if (target == null || target != observedWindow || own || protectedWindow || root.isPassword ||
            liveKeys.values.any { it.windowId != target || it.isPassword }) {
            continuation.resume(null)
            return@suspendCancellableCoroutine
        }
        val callback = object : TakeScreenshotCallback {
            override fun onSuccess(screenshot: ScreenshotResult) {
                if (!continuation.isActive || pickRoot()?.windowId != target || protectedWindow) {
                    screenshot.hardwareBuffer.close()
                    if (continuation.isActive) continuation.resume(null)
                    return
                }
                val bytes = runCatching { encode(screenshot) }.getOrNull()
                if (continuation.isActive) continuation.resume(bytes)
            }

            override fun onFailure(errorCode: Int) {
                if (continuation.isActive) continuation.resume(null)
            }
        }
        takeScreenshotOfWindow(target, mainExecutor, callback)
    }

    private fun tap(action: AgentAction.Tap, nodes: List<UiNode>): ExecResult {
        val node = nodes.firstOrNull { it.id == action.nodeId }
            ?: return ExecResult(false, "node ${action.nodeId} is not in the tree")
        if (ManualScreens.manualControl(node)) return ExecResult(false, ManualScreens.MESSAGE)
        val handle = liveKeys[node.sourceKey]
            ?: return ExecResult(false, "node ${action.nodeId} is gone")
        if (!handle.isEnabled || !handle.isVisibleToUser) return ExecResult(false, "That control isn't available.")
        if (node.packageName == "com.whatsapp" && WriteActionSafeguard.isSubmission(node)) {
            val editor = WhatsAppComposer.entry(nodes)?.let { liveKeys[it.sourceKey] }
            if (editor == null || !editor.refresh() || !editor.isVisibleToUser || !editor.isEnabled ||
                editor.isPassword || editor.isShowingHintText || editor.windowId != node.windowId ||
                editor.packageName?.toString() != node.packageName ||
                editor.viewIdResourceName?.substringAfterLast('/') != "entry" ||
                !WhatsAppComposer.canSend(nodes, editor.editorState())) {
                return ExecResult(false, "I couldn't verify the WhatsApp draft. Nothing was sent.")
            }
        }
        if (node.selected && node.role == "tab") return ExecResult(true, node.label)
        if (clickNode(handle)) return ExecResult(true, node.label)
        if (node.clickable || WriteActionSafeguard.requiresExplicitRequest(action, nodes)) {
            return ExecResult(false, "The app did not accept that tap.")
        }
        // Clock's "ALARM" label is a non-clickable child of the tab.
        var parent = handle.parent
        var hops = 0
        while (parent != null && hops++ < 8) {
            val ancestor = parent
            if (ancestor.isClickable) {
                val control = nodes.singleOrNull { liveKeys[it.sourceKey] == ancestor }
                val allowed = control != null && control.enabled && control.clickable && !ManualScreens.manualControl(control) &&
                    !WriteActionSafeguard.requiresExplicitRequest(AgentAction.Tap(control.id), nodes) &&
                    !WriteActionSafeguard.isPayment(control)
                val clicked = allowed && ancestor.isVisibleToUser && clickNode(ancestor)
                runCatching { ancestor.recycle() }
                return ExecResult(clicked, if (clicked) node.label else "I couldn't verify that control.")
            }
            parent = ancestor.parent
            runCatching { ancestor.recycle() }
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

    private fun AccessibilityNodeInfo.editorState() = WhatsAppComposer.Editor(
        text?.toString().orEmpty(), hintText?.toString().orEmpty(), textSelectionStart, textSelectionEnd,
    )

    private fun stillEmpty(handle: AccessibilityNodeInfo, nodes: List<UiNode>): Boolean {
        if (handle.isShowingHintText || handle.text.isNullOrEmpty()) return true
        if (treeLimited || handle.packageName?.toString() != "com.whatsapp" ||
            handle.viewIdResourceName?.substringAfterLast('/') != "entry") return false
        val indicator = WhatsAppComposer.emptyIndicator(nodes, handle.editorState()) ?: return false
        val mic = liveKeys[indicator.sourceKey] ?: return false
        return mic.refresh() && mic.isVisibleToUser && mic.isEnabled && mic.windowId == handle.windowId &&
            mic.packageName?.toString() == indicator.packageName &&
            mic.viewIdResourceName?.substringAfterLast('/') == indicator.resourceId
    }

    private fun type(action: AgentAction.Type, nodes: List<UiNode>): ExecResult {
        val target = nodes.singleOrNull { it.id == action.nodeId && it.editable }
            ?: return ExecResult(false, "The text field is no longer available.")
        var handle = liveKeys[target.sourceKey]
            ?: return ExecResult(false, "The text field is no longer available.")
        if (handle.isPassword || !handle.isEnabled || !handle.isVisibleToUser) {
            return ExecResult(false, "I can't write in that field.")
        }
        val verifyField = ChatTargets.isEntry(target.packageName, target.resourceId) ||
            WhatsAppSearch.isSearchInput(target.packageName, target.resourceId)
        var current = nodes
        if (!handle.isFocused) {
            handle.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
            if (verifyField) {
                // Focus may restore a saved draft or swap the editor. Reacquire its live handle.
                val fresh = captureTree()
                current = fresh
                val rebound = NodeRebind.align(action, nodes, fresh) as? AgentAction.Type
                    ?: return ExecResult(false, "The chat or draft changed. Nothing was typed.")
                val field = fresh.singleOrNull { it.id == rebound.nodeId && it.editable }
                handle = field?.let { liveKeys[it.sourceKey] }
                    ?: return ExecResult(false, "The text field is no longer available.")
            }
        }
        if (verifyField && (!handle.refresh() || !handle.isFocused || !handle.isEnabled ||
                !handle.isVisibleToUser || handle.isPassword || handle.windowId != target.windowId ||
                handle.packageName?.toString() != target.packageName ||
                handle.viewIdResourceName?.substringAfterLast('/') != target.resourceId.substringAfterLast('/') ||
                !stillEmpty(handle, current))) {
            return ExecResult(false, "The chat or draft changed. Nothing was typed.")
        }
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, action.text)
        }
        // Never paste again after a delayed response, or type into another focused field.
        val accepted = handle.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        if (!accepted) return ExecResult(false, "This app didn't accept text in that field.")
        val prompt = target.packageName == "com.whatsapp" && target.resourceId == "entry" &&
            WhatsAppComposer.needsReadback(action.text)
        if (!prompt && handle.refresh() && handle.text?.toString() == action.text) return ExecResult(true, action.text)
        // The agent rechecks delayed text updates on a fresh tree without blocking the main thread.
        return ExecResult(false, "Waiting for draft readback", pendingReadback = true)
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

    private fun searchMaps(query: String): ExecResult {
        val maps = "com.google.android.apps.maps"
        val intent = Intent(Intent.ACTION_VIEW, ("geo:0,0?q=" + Uri.encode(query)).toUri())
            .setPackage(maps)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return try {
            startActivity(intent)
            noteOpened(maps)
            ExecResult(true, "Google Maps")
        } catch (_: RuntimeException) {
            ExecResult(false, "I couldn't open Google Maps.")
        }
    }

    private fun composeEvent(event: CalendarDraft.Ready): ExecResult {
        val editor = Intent(Intent.ACTION_INSERT, CalendarContract.Events.CONTENT_URI)
            .putExtra(CalendarContract.Events.TITLE, event.title)
            .putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, event.startMillis)
            .putExtra(CalendarContract.EXTRA_EVENT_END_TIME, event.endMillis)
            .putExtra(CalendarContract.Events.EVENT_TIMEZONE, event.zoneId)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return try {
            startActivity(editor)
            ExecResult(true, "Requested a calendar draft. Review it in Calendar before saving.")
        } catch (_: RuntimeException) {
            ExecResult(false, "I couldn't open a calendar editor.")
        }
    }

    private fun openPage(page: AgentAction.Page): ExecResult {
        val intent = when (page) {
            AgentAction.Page.ALARMS -> Intent(AlarmClock.ACTION_SHOW_ALARMS)
            AgentAction.Page.EVENT -> Intent(Intent.ACTION_INSERT, CalendarContract.Events.CONTENT_URI)
        }
        return try {
            startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            ExecResult(true, page.title)
        } catch (_: RuntimeException) {
            ExecResult(false, "No app could open that screen.")
        }
    }

    private fun openApp(name: String): ExecResult {
        val query = name.trim()
        val main = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val matches = packageManager.queryIntentActivities(main, 0)
        val exactPackage = matches.firstOrNull { it.activityInfo.packageName.equals(query, ignoreCase = true) }
        val exactLabel = matches.firstOrNull { it.loadLabel(packageManager).toString().equals(query, ignoreCase = true) }
        val contained = matches.singleOrNull {
            query.length >= 3 && it.loadLabel(packageManager).toString().contains(query, ignoreCase = true)
        }
        val chosen = when {
            query.equals("WhatsApp", ignoreCase = true) -> matches.firstOrNull { it.activityInfo.packageName == "com.whatsapp" }
            query.equals("Calendar", ignoreCase = true) -> matches.firstOrNull {
                it.activityInfo.packageName == "com.google.android.calendar"
            } ?: exactLabel ?: contained
            query == "com.google.android.deskclock" -> exactPackage
            else -> exactPackage ?: exactLabel ?: contained
        }
        if (chosen == null) return ExecResult(false, "no app named $query")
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
            ExecResult(false, "Could not open that app.")
        }
    }

    private fun openSettings(intentAction: String): ExecResult {
        val launch = Intent(intentAction).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return try {
            startActivity(launch)
            ExecResult(true, intentAction)
        } catch (error: Throwable) {
            ExecResult(false, "Could not open those settings.")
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
     * A non-focusable tooltip can be an application window above Clock or a composer.
     * Read the window receiving input, even when the tooltip belongs to the same app.
     * A focused dialog still takes precedence over its underlying activity.
     */
    private fun pickRoot(): AccessibilityNodeInfo? {
        val waitingFor = awaitedPkg()
        val visible = windows
        if (visible.any { it.type == AccessibilityWindowInfo.TYPE_SYSTEM && it.isFocused }) {
            manualPackage = "com.android.systemui"
            protectedWindow = true
            return null
        }
        val applications = visible.filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
        val foreground = applications.maxWithOrNull(
            compareBy<AccessibilityWindowInfo>({ it.isFocused }, { it.isActive }, { it.layer }),
        )
        val root = if (foreground == null) rootInActiveWindow else foreground.root
        if (root == null || root.packageName.isNullOrBlank()) return null
        if (waitingFor != null && root.packageName.toString() != waitingFor) return null
        awaitedPackage = null
        return root
    }

    private fun walk(info: AccessibilityNodeInfo, bag: MutableMap<Int, AccessibilityNodeInfo>, depth: Int): RawNode {
        val key = bag.size
        bag[key] = info
        val children = ArrayList<RawNode>()
        if (info.isPassword) {
            protectedWindow = true
            return RawNode(key, "Protected", "", "", false, false, false, visible = false)
        }
        if (info.childCount > 0 && (depth >= 30 || bag.size >= 800)) {
            protectedWindow = true
            treeLimited = true
        }
        if (depth < 30 && bag.size < 800) {
            for (index in 0 until info.childCount) {
                if (bag.size >= 800) {
                    treeLimited = true
                    protectedWindow = true
                    break
                }
                val child = info.getChild(index) ?: continue
                children += walk(child, bag, depth + 1)
            }
        }
        val pkg = info.packageName?.toString().orEmpty()
        val resource = info.viewIdResourceName?.substringAfterLast('/').orEmpty()
        val (text, description) = NodeLabels.textAndDescription(
            text = if (info.isShowingHintText) "" else info.text?.toString().orEmpty(),
            contentDescription = info.contentDescription?.toString().orEmpty(),
            tooltip = info.tooltipText?.toString().orEmpty(),
            hint = info.hintText?.toString().orEmpty(),
            preserveInput = ChatTargets.isEntry(pkg, resource) || WhatsAppSearch.isSearchInput(pkg, resource),
        )
        val rect = Rect()
        info.getBoundsInScreen(rect)
        return RawNode(
            sourceKey = key,
            className = info.className?.toString().orEmpty(),
            text = text,
            contentDescription = description,
            clickable = info.isClickable,
            editable = info.isEditable || info.actionList.any {
                it.id == AccessibilityNodeInfo.ACTION_SET_TEXT
            },
            enabled = info.isEnabled,
            windowId = info.windowId,
            scrollable = info.isScrollable,
            visible = info.isVisibleToUser,
            packageName = pkg,
            selected = info.isSelected,
            checked = info.isChecked,
            focused = info.isFocused,
            checkable = info.isCheckable,
            bounds = Bounds(rect.left, rect.top, rect.right, rect.bottom),
            resourceId = resource,
            children = children,
        )
    }

    private fun headerFor(nodes: List<UiNode>): ScreenHeader {
        val pkg = observedPackage.ifBlank { nodes.firstOrNull { it.packageName.isNotBlank() }?.packageName.orEmpty() }
        val app = appLabel(pkg)
        val screen = nodes.firstOrNull { it.selected && it.label.isNotBlank() }?.label.orEmpty()
        val keyboard = runCatching { windows }.getOrNull().orEmpty()
            .any { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }
        return ScreenHeader(
            app = app,
            screen = screen,
            keyboard = keyboard,
            packageName = pkg,
            hint = AppHints.line(pkg, app),
            inspectedNodes = inspectedNodes,
            treeLimited = treeLimited,
            protectedContent = protectedWindow,
        )
    }

    private fun appLabel(pkg: String): String {
        if (pkg.isBlank()) return ""
        return runCatching {
            packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString()
        }.getOrDefault("")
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
