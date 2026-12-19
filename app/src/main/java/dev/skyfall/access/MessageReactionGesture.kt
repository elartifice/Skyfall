package dev.skyfall.access

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.graphics.Rect
import android.os.SystemClock
import android.view.ViewConfiguration
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import dev.skyfall.core.ExecResult
import dev.skyfall.core.MessageReaction
import kotlin.coroutines.resume
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull

/** Only the explicit, confirmed reaction route may inspect this non-focused Messages popup. */
internal suspend fun SkyfallAccessibilityService.react(
    target: MessageReaction.Target,
    stopped: () -> Boolean,
): ExecResult {
    val changed = ExecResult(false, "I couldn't verify the selected text and reaction. Please check Messages.")
    if (stopped() || MessageReaction.target(captureTree()) != target) return changed
    val current = windows.singleOrNull { it.isFocused && it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
        ?: return changed
    if (current.id != target.message.windowId || windows.any {
            it.type == AccessibilityWindowInfo.TYPE_APPLICATION && it.layer > current.layer
        }) return changed

    // Messages exposes the text bounds but doesn't expose ACTION_LONG_CLICK on this bubble.
    val rect = target.message.bounds
    val x = (rect.left + rect.right) / 2
    val y = (rect.top + rect.bottom) / 2
    if (windows.any { w ->
            w.layer > current.layer && Rect().also { w.getBoundsInScreen(it) }.contains(x, y)
        }) return changed
    val path = Path().apply { moveTo(x.toFloat(), y.toFloat()) }
    val duration = ViewConfiguration.getLongPressTimeout().toLong() + 180
    val gesture = GestureDescription.Builder()
        .addStroke(GestureDescription.StrokeDescription(path, 0, duration)).build()
    if (stopped()) return changed
    val selected = withTimeoutOrNull(duration + 1200) {
        suspendCancellableCoroutine<Boolean> { result ->
            val callback = object : AccessibilityService.GestureResultCallback() {
                override fun onCompleted(gesture: GestureDescription) { if (result.isActive) result.resume(true) }
                override fun onCancelled(gesture: GestureDescription) { if (result.isActive) result.resume(false) }
            }
            if (!dispatchGesture(gesture, callback, null)) result.resume(false)
        }
    }
    if (selected != true) return changed
    val deadline = SystemClock.uptimeMillis() + 1200
    while (!stopped() && SystemClock.uptimeMillis() < deadline) {
        delay(90)
        if (stopped()) return changed
        val nodes = captureTree()
        if (!MessageReaction.selected(target, nodes)) continue
        val apps = windows.filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
        val host = apps.singleOrNull { it.isFocused && it.id == current.id } ?: return changed
        val popup = apps.singleOrNull { it.layer > host.layer } ?: continue
        val root = popup.root ?: continue
        if (root.packageName != target.message.packageName) return changed
        val bounds = Rect().also { popup.getBoundsInScreen(it) }
        val button = thumbsUpButton(root, bounds) ?: continue
        if (stopped()) return changed
        // One attempt. Do not retry on a timeout or claim carrier delivery.
        return if (button.performAction(AccessibilityNodeInfo.ACTION_CLICK)) ExecResult(true, "Thumbs up")
            else changed
    }
    return changed
}

private const val THUMBS_UP = "React with Thumbs up"

// The Compose popup exposes the label on a child beside a decorative node.
// Its virtual views are traversable but do not implement Android's text lookup.
private fun thumbsUpButton(root: AccessibilityNodeInfo, bounds: Rect): AccessibilityNodeInfo? {
    val candidates = mutableListOf<AccessibilityNodeInfo>()
    var budget = 96
    fun visit(node: AccessibilityNodeInfo, depth: Int): Boolean {
        if (--budget < 0 || depth > 12 || node.windowId != root.windowId ||
            node.packageName != root.packageName) return false
        if (node.isVisibleToUser && node.contentDescription?.toString() == THUMBS_UP) {
            candidates.add(node)
        }
        for (i in 0 until node.childCount) {
            if (!visit(node.getChild(i) ?: return false, depth + 1)) return false
        }
        return true
    }
    if (!visit(root, 0)) return null
    val label = candidates.singleOrNull() ?: return null
    val button = label.parent ?: return null
    if (!button.refresh() || !button.isClickable || !button.isEnabled || button.isSelected ||
        button.isChecked || !button.isVisibleToUser || button.packageName != root.packageName ||
        button.windowId != root.windowId) return null
    val rect = Rect().also { button.getBoundsInScreen(it) }
    if (rect.isEmpty || !bounds.contains(rect)) return null
    val children = (0 until button.childCount).map { button.getChild(it) ?: return null }
    if (children.any { it.isClickable || !it.text.isNullOrBlank() }) return null
    val icon = children.singleOrNull { !it.contentDescription.isNullOrBlank() } ?: return null
    return button.takeIf {
        icon == label && icon.isVisibleToUser && icon.contentDescription.toString() == THUMBS_UP &&
            Rect().also { icon.getBoundsInScreen(it) } == rect
    }
}
