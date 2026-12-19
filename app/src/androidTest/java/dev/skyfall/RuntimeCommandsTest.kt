package dev.skyfall

import android.os.SystemClock
import android.widget.EditText
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.skyfall.access.OverlayPill
import dev.skyfall.core.Paths
import dev.skyfall.core.StepLog
import dev.skyfall.core.WriteActionSafeguard
import dev.skyfall.runtime.SkyfallRuntime
import dev.skyfall.ui.TypeTargetActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Runs the app's normal agent, overlay and real accessibility dispatch. Only
 * the bundled activity receives text; its Send button sets a local TextView.
 */
@RunWith(AndroidJUnit4::class)
class RuntimeCommandsTest {
    @Test
    fun typingCreatesAnUnsentDraftWithoutCountdown() = withMessageTarget { target ->
        val draft = "Running ten minutes late"
        target.run("type $draft")
        val step = target.finish().single()
        assertEquals("type", step.tool)
        assertTrue(step.executed && step.totalMs < WriteActionSafeguard.HOLD_MS)
        target.onScreen {
            assertEquals(draft, it.field.text.toString())
            assertTrue(it.result.text.isEmpty())
        }
    }

    @Test
    fun typingIsImmediateAndOnlySendCountsDown() = withMessageTarget { target ->
        target.run("type how are you doing and send a message")
        target.awaitSendCountdown()
        val countdown = target.runtime.overlay.value
        assertEquals("Countdown", countdown.title)
        assertEquals("fast", countdown.route)
        assertFalse(countdown.voiceCancel)
        assertFalse(countdown.listening)
        target.onScreen {
            assertEquals("how are you doing", it.field.text.toString())
            assertTrue(it.result.text.isEmpty())
        }

        val steps = target.finish()
        assertEquals(listOf("type", "tap"), steps.map { it.tool })
        assertTrue(steps.all { it.path == Paths.FAST && it.executed })
        assertTrue(steps.first().totalMs < WriteActionSafeguard.HOLD_MS)
        assertTrue(steps.last().totalMs >= WriteActionSafeguard.HOLD_MS)
        target.onScreen {
            assertEquals("sent", it.result.text.toString())
            assertTrue(target.runtime.overlay.value.title.startsWith(it.getString(R.string.step_done)))
        }
    }

    @Test
    fun cancelAtSendPreservesDraftAndLeavesOutboxEmpty() = withMessageTarget { target ->
        val draft = "Running ten minutes late"
        target.run("type $draft and send a message")
        target.awaitSendCountdown()
        target.onScreen {
            assertEquals(draft, it.field.text.toString())
            assertTrue(it.result.text.isEmpty())
            target.runtime.requestStop()
        }

        val steps = target.finish()
        assertEquals(listOf("type", "tap"), steps.map { it.tool })
        assertTrue(steps.first().executed)
        assertFalse(steps.last().executed)
        assertEquals("cancelled", steps.last().detail)
        target.onScreen {
            val receipt = target.runtime.overlay.value
            assertEquals(it.getString(R.string.step_cancelled), receipt.title)
            assertTrue(receipt.visible)
            assertFalse(receipt.voiceCancel)
            assertTrue(receipt.countdownSec == null)
            assertEquals(draft, it.field.text.toString())
            assertTrue(it.result.text.isEmpty())
        }
    }

    @Test
    fun accessibilityShortcutCancelsPendingSend() = withMessageTarget { target ->
        val draft = "Keep this draft"
        target.setDraft(draft)
        target.run("send message")
        target.awaitSendCountdown()
        target.onScreen { target.runtime.onAccessibilityButton() }
        val step = target.finish().single()
        assertFalse(step.executed)
        assertEquals("cancelled", step.detail)
        target.onScreen {
            assertEquals(draft, it.field.text.toString())
            assertTrue(it.result.text.isEmpty())
        }
    }

    @Test
    fun editedDraftPastTheCompactLabelLimitCannotBeSent() = withMessageTarget { target ->
        val prefix = "A deliberately long draft that has the same first sixty characters in both versions. "
        target.setDraft(prefix + "Original")
        target.run("send message")
        target.awaitSendCountdown()
        target.setDraft(prefix + "Edited")
        val step = target.finish().single()
        assertEquals(Paths.FAST, step.path)
        assertFalse(step.executed)
        assertTrue("The changed draft must be rejected on revalidation", step.detail.contains("draft changed", ignoreCase = true))
        target.onScreen {
            assertEquals(prefix + "Edited", it.field.text.toString())
            assertTrue(it.result.text.isEmpty())
        }
    }
}

internal val TypeTargetActivity.field: EditText get() = findViewById(R.id.type_target)
internal val TypeTargetActivity.result: TextView get() = findViewById(R.id.send_result)

internal fun withMessageTarget(test: (MessageTarget) -> Unit) {
    withSkyfallService { runtime, _ ->
        ActivityScenario.launch(TypeTargetActivity::class.java).use { scenario ->
            val target = MessageTarget(runtime, scenario)
            try {
                target.awaitReady()
                test(target)
            } finally {
                if (runtime.busy.value) {
                    InstrumentationRegistry.getInstrumentation().runOnMainSync { runtime.requestStop() }
                }
            }
        }
    }
}

internal class MessageTarget(
    val runtime: SkyfallRuntime,
    private val scenario: ActivityScenario<TypeTargetActivity>,
) {
    private var command = ""

    fun onScreen(block: (TypeTargetActivity) -> Unit) {
        scenario.onActivity { block(it) }
    }

    fun awaitReady(draft: String? = null) {
        await("synthetic message form", if (draft == null) 14_000L else 2_000L) {
            var ready = false
            onScreen { activity ->
                val tree = runtime.service?.captureTree().orEmpty()
                ready = (draft != null || !runtime.busy.value) && OverlayPill.canCancel() &&
                    tree.any { it.packageName == activity.packageName && it.resourceId == "type_target" &&
                        it.editable && (draft == null || it.inputValue == draft) } &&
                    tree.any { it.packageName == activity.packageName && it.resourceId == "send_target" && it.clickable }
            }
            ready
        }
    }

    fun setDraft(text: String) {
        onScreen { it.field.setText(text) }
        awaitReady(text)
    }

    fun run(text: String) {
        command = text
        onScreen { activity ->
            // Abort before dispatch if the foreground app changed.
            check(runtime.service?.captureTree().orEmpty().any {
                it.packageName == activity.packageName && it.resourceId == "type_target"
            })
            runtime.runUtterance(text)
        }
    }

    fun awaitSendCountdown() {
        await("send cancel window", 14_000) {
            if (!runtime.busy.value && runtime.runs.value.firstOrNull()?.utterance == command) {
                error("Command finished before Send. ${diagnostics()}")
            }
            val state = runtime.overlay.value
            if (!state.visible || !state.busy || state.countdownSec == null) return@await false
            assertTrue("The first countdown must be for Send", state.subtitle.contains("send", ignoreCase = true))
            assertFalse(state.subtitle.contains("tap("))
            true
        }
    }

    fun finish(): List<StepLog> {
        await("command completion", 8_000) {
            !runtime.busy.value && runtime.runs.value.firstOrNull()?.utterance == command
        }
        return runtime.runs.value.first().steps
    }

    private fun await(label: String, timeoutMs: Long, predicate: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < deadline) {
            if (predicate()) return
            SystemClock.sleep(40)
        }
        error("Timed out waiting for $label. ${diagnostics()}")
    }

    /** Inspect only our two synthetic controls. Do not print other apps, screens or prior commands. */
    private fun diagnostics(): String = buildString {
        append("Busy=${runtime.busy.value}, service=${runtime.service != null}, visible=${runtime.overlay.value.visible}")
        val run = runtime.runs.value.firstOrNull()?.takeIf { command.isNotEmpty() && it.utterance == command }
        onScreen { activity ->
            val tree = runtime.service?.captureTree().orEmpty()
            val form = tree.filter { it.packageName == activity.packageName && it.resourceId in setOf("type_target", "send_target") }
            append(", attached=${OverlayPill.canCancel()}, focus=${activity.hasWindowFocus()}")
            append(", nodes=${tree.size}, fieldLength=${activity.field.length()}")
            val rect = android.graphics.Rect()
            val shown = activity.field.getGlobalVisibleRect(rect)
            append(", fieldShown=$shown fieldRect=$rect")
            form.forEach { node ->
                append(", ${node.resourceId}[w=${node.windowId},editable=${node.editable},click=${node.clickable},")
                append("enabled=${node.enabled},length=${node.inputValue.length}]")
            }
            run?.steps?.forEach { step ->
                append(", ${step.tool} ${step.path} ok=${step.executed} ${step.totalMs}ms")
                if (!step.executed && form.isNotEmpty() && step.path == Paths.FAST) append(" ${step.detail.take(120)}")
            }
        }
    }
}
