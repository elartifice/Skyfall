package dev.skyfall

import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.skyfall.core.AgentAction
import dev.skyfall.core.FastPath
import dev.skyfall.core.NodeRebind
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/** Low-level dispatch. RuntimeCommandsTest also exercises the real confirmation waits. */
@RunWith(AndroidJUnit4::class)
class TypeSendTest {
    @Test
    fun typeLandsInTheFieldAndSendClicks() = withMessageTarget { target ->
        target.onScreen {
            val service = requireNotNull(target.runtime.service)
            val before = service.captureTree()
            val field = before.single { it.editable && it.resourceId == "type_target" }
            val fresh = service.captureTree()
            val action = requireNotNull(NodeRebind.align(AgentAction.Type(field.id, "how are you"), before, fresh))
            val result = service.perform(action, fresh)
            check(result.ok || result.pendingReadback) { result.detail }
        }
        target.awaitReady("how are you")
        target.onScreen { activity ->
            assertEquals("how are you", activity.field.text.toString())
            val service = requireNotNull(target.runtime.service)
            val nodes = service.captureTree()
            val send = FastPath.match("click send", nodes) as AgentAction.Tap
            check(nodes.single { it.id == send.nodeId }.resourceId == "send_target")
            val result = service.perform(send, nodes)
            check(result.ok) { result.detail }
        }
        target.onScreen { assertEquals("sent", it.result.text.toString()) }
    }
}
