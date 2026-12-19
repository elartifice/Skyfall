package dev.skyfall

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.TimePickerDialog
import android.app.UiAutomation
import android.os.Bundle
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.skyfall.core.CalendarControls
import dev.skyfall.core.NodeLabels
import dev.skyfall.core.RawNode
import dev.skyfall.core.UiNode
import dev.skyfall.core.UiTreeCompactor
import dev.skyfall.ui.TypeTargetActivity
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalTime

/** Test the platform picker itself. The host remains Skyfall, so the Calendar command cannot run here. */
@RunWith(AndroidJUnit4::class)
class CalendarPickerTest {
    @Test fun platformPickerExposesTheSameTimeInClockAndKeyboardModes() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val automation = instrumentation.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
        val info = automation.serviceInfo
        val previous = info.flags
        val host = instrumentation.targetContext.packageName
        try {
            info.flags = previous or AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
            automation.serviceInfo = info
            ActivityScenario.launch(TypeTargetActivity::class.java).use { scenario ->
                var dialog: TimePickerDialog? = null
                var accepted = false
                try {
                    scenario.onActivity { activity ->
                        dialog = TimePickerDialog(activity, { _, _, _ -> accepted = true }, 15, 15, false).apply { show() }
                    }
                    val clock = awaitPicker(automation, host, numeric = false)
                    assertEquals(LocalTime.of(15, 15), clock.time)
                    val toggle = checkNotNull(clock.modeSwitch) { "Missing platform keyboard control" }
                    val root = checkNotNull(automation.rootInActiveWindow)
                    check(root.packageName?.toString() == host && root.windowId == toggle.windowId)
                    val period = checkNotNull(clock.periodFor(clock.time))
                    val pm = root.findAccessibilityNodeInfosByViewId("android:id/${period.resourceId}").single()
                    check(pm.isChecked && pm.isEnabled && pm.isClickable)
                    check(pm.performAction(AccessibilityNodeInfo.ACTION_CLICK))
                    assertTrue(clock.sameDialog(awaitPicker(automation, host, numeric = false, expected = clock.time)))
                    val button = root.findAccessibilityNodeInfosByViewId("android:id/${toggle.resourceId}").single()
                    check(button.isClickable && button.isEnabled && button.windowId == toggle.windowId)
                    assertTrue(button.performAction(AccessibilityNodeInfo.ACTION_CLICK))
                    val keyboard = awaitPicker(automation, host, numeric = true, expected = clock.time)
                    assertTrue(clock.sameDialog(keyboard))
                    assertEquals(clock.time, keyboard.time)
                    assertTrue(keyboard.hour.editable && keyboard.minute.editable)
                    for ((control, text) in listOf(keyboard.hour to "5", keyboard.minute to "30")) {
                        val active = checkNotNull(automation.rootInActiveWindow)
                        check(active.packageName?.toString() == host && active.windowId == control.windowId)
                        val field = active.findAccessibilityNodeInfosByViewId("android:id/${control.resourceId}").single()
                        check(field.isEnabled && field.isEditable)
                        field.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
                        val args = Bundle().apply {
                            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
                        }
                        assertTrue(field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args))
                        val after = awaitPicker(automation, host, numeric = true, written = control.resourceId to text)
                        assertTrue(clock.sameDialog(after))
                        assertEquals(LocalTime.of(17, if (control == keyboard.hour) 15 else 30), after.time)
                    }
                    scenario.onActivity {
                        assertTrue(dialog?.isShowing == true)
                        assertFalse(accepted)
                    }
                } finally {
                    scenario.onActivity { dialog?.dismiss() }
                }
            }
        } finally {
            info.flags = previous
            automation.serviceInfo = info
        }
    }

    private fun awaitPicker(
        automation: UiAutomation, host: String, numeric: Boolean, written: Pair<String, String>? = null, expected: LocalTime? = null,
    ): CalendarControls.Picker {
        val deadline = SystemClock.elapsedRealtime() + 2_500
        var nodes = emptyList<UiNode>()
        do {
            val root = automation.rootInActiveWindow
            if (root?.packageName?.toString() == host &&
                root.findAccessibilityNodeInfosByViewId("android:id/button1").isNotEmpty()) {
                nodes = UiTreeCompactor.compact(read(root))
                check(nodes.all { it.packageName == host })
                val picker = CalendarControls.picker(nodes)
                if (picker != null && picker.numeric == numeric && (expected == null || picker.time == expected) && (numeric || picker.modeSwitch != null) &&
                    (written == null || nodes.any { it.resourceId == written.first && it.inputValue == written.second })) return picker
            }
            SystemClock.sleep(80)
        } while (SystemClock.elapsedRealtime() < deadline)
        // Report only the local test dialog's controls. Never print data from other windows.
        val controls = nodes.filter { it.resourceId.isNotBlank() }.joinToString {
            "${it.resourceId}=${it.label}[${it.role},${it.selected},${it.checked},enabled=${it.enabled},tap=${it.clickable},scroll=${it.scrollable},edit=${it.editable},text=${it.text},input=${it.inputValue}]"
        }
        error("Platform time picker numeric=$numeric recognized=${CalendarControls.picker(nodes)?.time}. $controls")
    }

    private fun read(node: AccessibilityNodeInfo): RawNode {
        val (text, description) = NodeLabels.textAndDescription(
            if (node.isShowingHintText) "" else node.text?.toString().orEmpty(),
            node.contentDescription?.toString().orEmpty(),
            node.tooltipText?.toString().orEmpty(),
            node.hintText?.toString().orEmpty(),
        )
        return RawNode(
            className = node.className?.toString().orEmpty(),
            resourceId = node.viewIdResourceName?.substringAfterLast('/').orEmpty(),
            text = text, contentDescription = description,
            clickable = node.isClickable, editable = node.isEditable ||
                node.actionList.any { it.id == AccessibilityNodeInfo.ACTION_SET_TEXT },
            scrollable = node.isScrollable, visible = node.isVisibleToUser, enabled = node.isEnabled,
            packageName = node.packageName?.toString().orEmpty(), windowId = node.windowId,
            checked = node.isChecked, checkable = node.isCheckable, selected = node.isSelected,
            children = (0 until node.childCount).mapNotNull { node.getChild(it)?.let(::read) },
        )
    }
}
