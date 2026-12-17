package dev.skyfall.access

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Path
import android.os.Bundle
import android.view.Display
import android.view.accessibility.AccessibilityNodeInfo
import dev.skyfall.SkyfallApp
import dev.skyfall.core.AgentAction
import dev.skyfall.core.ExecResult
import dev.skyfall.core.RawNode
import dev.skyfall.core.UiNode
import dev.skyfall.core.UiTreeCompactor
import java.io.ByteArrayOutputStream
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine

class SkyfallAccessibilityService : AccessibilityService() {
    private var liveKeys = mapOf<Int, AccessibilityNodeInfo>()

    override fun onServiceConnected() {
        super.onServiceConnected()
        val runtime = SkyfallApp.from(this).runtime
        runtime.attachService(this)
        OverlayPill.attach(this, runtime)
    }

    override fun onDestroy() {
        OverlayPill.detach()
        SkyfallApp.from(this).runtime.detachService(this)
        releaseLive()
        super.onDestroy()
    }

    override fun onAccessibilityEvent(event: android.view.accessibility.AccessibilityEvent?) = Unit

    override fun onInterrupt() = Unit

    fun captureTree(): List<UiNode> {
        val root = rootInActiveWindow ?: return emptyList()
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
        val ok = handle.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        return ExecResult(ok, if (ok) node.label else "tap failed: ${node.label}")
    }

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
        val ok = handle.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        return ExecResult(ok, if (ok) node.label else "type failed: ${node.label}")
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
            ExecResult(true, chosen.loadLabel(packageManager).toString())
        } catch (error: Throwable) {
            ExecResult(false, error.message ?: "open failed")
        }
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
        return RawNode(
            sourceKey = key,
            className = info.className?.toString().orEmpty(),
            text = info.text?.toString().orEmpty(),
            contentDescription = info.contentDescription?.toString().orEmpty(),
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
