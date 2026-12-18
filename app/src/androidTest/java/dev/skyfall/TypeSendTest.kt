package dev.skyfall

import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import dev.skyfall.core.AgentAction
import dev.skyfall.core.FastPath
import dev.skyfall.ui.TypeTargetActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * A real EditText, through the accessibility service, including the refresh
 * that happens after the confirm wait.
 */
@RunWith(AndroidJUnit4::class)
class TypeSendTest {
    @Test
    fun typeLandsInTheFieldAndSendClicks() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val device = UiDevice.getInstance(instrumentation)
        val component = "dev.skyfall/dev.skyfall.access.SkyfallAccessibilityService"
        instrumentation.uiAutomation.executeShellCommand(
            "settings put secure enabled_accessibility_services $component",
        ).close()
        instrumentation.uiAutomation.executeShellCommand(
            "settings put secure accessibility_enabled 1",
        ).close()

        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        context.startActivity(
            Intent(context, TypeTargetActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
        assertTrue(device.wait(Until.hasObject(By.clazz("android.widget.EditText")), 8_000))

        val runtime = SkyfallApp.from(context).runtime
        val deadline = System.currentTimeMillis() + 15_000
        while (runtime.service == null && System.currentTimeMillis() < deadline) {
            Thread.sleep(200)
        }
        val service = runtime.service ?: error("accessibility service did not connect")

        var typed = ""
        var before = emptyList<dev.skyfall.core.UiNode>()
        instrumentation.runOnMainSync { before = service.captureTree() }
        val field = before.first { it.editable }
        Thread.sleep(400)
        instrumentation.runOnMainSync {
            val fresh = service.captureTree()
            val action = dev.skyfall.core.NodeRebind.align(
                AgentAction.Type(field.id, "how are you"),
                before,
                fresh,
            )
            val result = service.perform(action, fresh)
            typed = result.detail
            check(result.ok) { result.detail }
        }
        val shown = device.findObject(By.clazz("android.widget.EditText")).text
        assertEquals("how are you", shown)
        assertEquals("how are you", typed)

        instrumentation.runOnMainSync {
            val nodes = service.captureTree()
            val send = FastPath.match("click send", nodes) as AgentAction.Tap
            val result = service.perform(send, nodes)
            check(result.ok) { result.detail }
        }
        assertTrue(device.wait(Until.hasObject(By.text("sent")), 3_000))
    }
}
