package dev.skyfall

import dev.skyfall.agent.SkyfallAgent
import dev.skyfall.core.AgentAction
import dev.skyfall.core.AppEntry
import dev.skyfall.core.AppIndex
import dev.skyfall.core.DevicePort
import dev.skyfall.core.ExecResult
import dev.skyfall.core.ModelOutput
import dev.skyfall.core.ModelPrompt
import dev.skyfall.core.NoVision
import dev.skyfall.core.Paths
import dev.skyfall.core.RawNode
import dev.skyfall.core.RunSignals
import dev.skyfall.core.Screen
import dev.skyfall.core.StepLog
import dev.skyfall.core.TextModel
import dev.skyfall.core.TreeText
import dev.skyfall.core.UiTreeCompactor
import dev.skyfall.core.VisionFallback
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue

/** The screens in assets/screens: the same files the app's model benchmark reads. */
object Screens {
    private val folder: File = listOf(File("src/main/assets/screens"), File("app/src/main/assets/screens"))
        .first { it.isDirectory }

    val names: List<String> get() = folder.list().orEmpty().filter { it.endsWith(".tree") }.sorted()

    fun text(name: String): String = File(folder, name).readText()

    fun load(name: String): Screen = TreeText.decode(text(name))

    /** A variant of a fixture, for a label or a layout the real app may also use. */
    fun edited(name: String, change: (String) -> String): Screen {
        val before = text(name)
        val after = change(before)
        check(after != before) { "the edit did not change $name" }
        return TreeText.decode(after)
    }

    /** The same screen after [text] was typed into the field with resource name [field]. */
    fun typed(screen: Screen, field: String, text: String): Screen {
        fun edit(node: RawNode): RawNode = node.copy(
            text = if (node.viewId.substringAfterLast('/') == field) text else node.text,
            children = node.children.map { edit(it) },
        )
        val raw = edit(checkNotNull(screen.raw))
        return screen.copy(nodes = UiTreeCompactor.compact(raw), raw = raw)
    }
}

val PHONE_APPS = listOf(
    AppEntry("Clock", "com.google.android.deskclock"),
    AppEntry("WhatsApp", "com.whatsapp"),
    AppEntry("X", "com.twitter.android"),
    AppEntry("Settings", "com.android.settings"),
    AppEntry("Maps", "com.google.android.apps.maps"),
    AppEntry("Calculator", "com.google.android.calculator"),
)

/**
 * A phone made of saved screens. It behaves like the accessibility service
 * where the agent can tell the difference: every look gets a new stamp, a tap
 * or a type on an older look is refused, and after an app is opened the screen
 * is blank until that app has drawn.
 */
class FakePhone(start: Screen, private val apps: List<AppEntry> = PHONE_APPS) : DevicePort {
    /** What was done, in words: "open X", "tap New post", "type tweet_text: hello", "back". */
    val log = ArrayList<String>()
    var looks = 0
        private set

    private var showing = start
    private val upcoming = ArrayDeque<Screen>()
    private val rules = ArrayList<Rule>()
    private var stamp = 0L

    private class Rule(val matches: (AgentAction, Screen) -> Boolean, val then: (AgentAction) -> List<Screen>)

    /** After [app] is opened, later looks show [then], one screen per look. Each rule fires once. */
    fun onOpen(app: String, vararg then: Screen) = apply {
        rules += Rule({ action, _ -> action is AgentAction.OpenApp && action.name.equals(app, ignoreCase = true) }) { then.toList() }
    }

    /** [name] is the element's title, its description, or its resource name. */
    fun onTap(name: String, vararg then: Screen) = apply {
        rules += Rule({ action, screen ->
            val node = (action as? AgentAction.Tap)?.let { screen.node(it.nodeId) }
            node != null && (node.idName == name || node.title.equals(name, true) || node.contentDescription.equals(name, true))
        }) { then.toList() }
    }

    fun onType(field: String, then: (String) -> Screen) = apply {
        rules += Rule({ action, screen ->
            action is AgentAction.Type && screen.node(action.nodeId)?.idName == field
        }) { action -> listOf(then((action as AgentAction.Type).text)) }
    }

    override fun observe(): Screen {
        looks++
        if (upcoming.isNotEmpty()) showing = upcoming.removeFirst()
        stamp++
        return showing.copy(stamp = stamp)
    }

    override fun apps(): List<AppEntry> = apps

    override suspend fun execute(action: AgentAction, screen: Screen): ExecResult {
        val needsNode = action is AgentAction.Tap || action is AgentAction.Type
        if (needsNode && screen.stamp != stamp) return ExecResult(false, "the screen changed before the action")
        val detail = when (action) {
            is AgentAction.Tap -> {
                val node = screen.node(action.nodeId) ?: return ExecResult(false, "node ${action.nodeId} is not in the tree")
                log += "tap ${node.title}"
                node.title
            }
            is AgentAction.Type -> {
                val node = screen.node(action.nodeId) ?: return ExecResult(false, "node ${action.nodeId} is not in the tree")
                if (!node.editable) return ExecResult(false, "node ${action.nodeId} is not a text field")
                log += "type ${node.idName}: ${action.text}"
                node.title.ifBlank { "field" }
            }
            is AgentAction.OpenApp -> {
                val app = AppIndex.find(action.name, apps)?.app ?: return ExecResult(false, "no app named ${action.name}")
                log += "open ${app.label}"
                app.label
            }
            is AgentAction.TapPoint -> "${action.x}, ${action.y}".also { log += "tap at $it" }
            is AgentAction.Scroll -> action.direction.also { log += "scroll $it" }
            AgentAction.Back -> "back".also { log += it }
            is AgentAction.OpenSettings -> action.intentAction.also { log += "settings $it" }
            is AgentAction.Answer -> action.text
        }
        val rule = rules.firstOrNull { it.matches(action, screen) }
        if (rule != null) {
            rules -= rule
            upcoming.clear()
            upcoming.addAll(rule.then(action))
        }
        return ExecResult(true, detail)
    }
}

/** Replies in order. With no replies it is a model that must not be asked. */
class FakeModel(private vararg val replies: String, override val ready: Boolean = true) : TextModel {
    override val id = "test-model"
    val prompts = ArrayList<ModelPrompt>()

    override suspend fun generate(prompt: ModelPrompt): ModelOutput {
        prompts += prompt
        val text = replies.getOrNull(prompts.size - 1)
            ?: return ModelOutput("", ttftMs = 0, totalMs = 0, error = "no reply scripted")
        return ModelOutput(text, ttftMs = 900, totalMs = 2_400)
    }
}

class FakeSignals(private val allow: Boolean = true) : RunSignals {
    /** The preview of every action that was held for the cancel window. */
    val held = ArrayList<String>()
    var stop = false

    override fun stopped(): Boolean = stop

    override suspend fun confirm(action: AgentAction, preview: String): Boolean {
        held += preview
        return allow
    }

    override fun overlay(title: String, subtitle: String, countdownSec: Int?) = Unit
}

class Run(val phone: FakePhone, val model: FakeModel, val signals: FakeSignals, val steps: List<StepLog>) {
    /** Every step ran on the deterministic path, inside the budget, and no model was asked. */
    fun assertFast(message: String = "") {
        assertTrue("$message no steps", steps.isNotEmpty())
        steps.forEach { step ->
            assertTrue("$message step ${step.step} ${step.path} ${step.detail}", step.path == Paths.FAST && step.executed && step.pass)
        }
        assertTrue("$message the model was asked", model.prompts.isEmpty())
    }
}

fun replay(
    command: String,
    phone: FakePhone,
    model: FakeModel = FakeModel(),
    signals: FakeSignals = FakeSignals(),
    vision: VisionFallback = NoVision,
): Run = runBlocking {
    val agent = SkyfallAgent(phone, model, vision, signals, pace = SkyfallAgent.Pace.NONE)
    Run(phone, model, signals, agent.run(command))
}
