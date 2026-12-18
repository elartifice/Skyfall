package dev.skyfall.core

/**
 * Knobs that keep the on-device model inside a 12 GB phone.
 * The LiteRT backend reads these instead of hard-coding a second copy.
 */
object RoutingConfig {
    const val DEFAULT_USE_GPU = false
    const val THINKING_ENABLED = false
    const val THINKING_TOKEN_BUDGET = 0
    /** An action is one short line. Decode is the slow half on a phone CPU, so keep it short. */
    const val MAX_OUTPUT_TOKENS = 64
    const val MAX_CONTEXT_TOKENS = 2048
    /** Greedy. Picking an element id is not a creative task, and the benchmark must repeat. */
    const val SAMPLER_TOP_K = 1
    const val SAMPLER_TOP_P = 1.0
    const val SAMPLER_TEMPERATURE = 0.0
    const val SAMPLER_SEED = 7
    const val MODEL_FILE_NAME = "gemma-4-E2B-it.litertlm"
    /** Reject HTML error pages and truncated downloads. The real file is ~2.5 GB. */
    const val MIN_MODEL_BYTES = 100L * 1024L * 1024L
}

object Paths {
    const val FAST = "fast-path"
    const val VLM = "vlm-fallback"
    /** Default model id. A step decided by a model is logged under that model's id. */
    const val GEMMA = "gemma-4-e2b"
}

data class Bounds(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val centerX: Int get() = (left + right) / 2
    val centerY: Int get() = (top + bottom) / 2
    val area: Long get() = (right - left).coerceAtLeast(0).toLong() * (bottom - top).coerceAtLeast(0)
    fun contains(x: Int, y: Int): Boolean = x in left until right && y in top until bottom
}

data class RawNode(
    val sourceKey: Int = 0,
    val className: String,
    val text: String,
    val contentDescription: String,
    val clickable: Boolean,
    val editable: Boolean,
    val scrollable: Boolean,
    val visible: Boolean = true,
    val packageName: String = "",
    val children: List<RawNode> = emptyList(),
    val viewId: String = "",
    val bounds: Bounds? = null,
    val selected: Boolean = false,
    val focused: Boolean = false,
    /** Null when the node is not a switch or a checkbox. */
    val checked: Boolean? = null,
)

data class UiNode(
    val id: Int,
    val className: String,
    val text: String,
    val contentDescription: String,
    val clickable: Boolean,
    val editable: Boolean,
    val scrollable: Boolean,
    val packageName: String = "",
    val sourceKey: Int = 0,
    /**
     * The separate texts behind [text]. A chat row is one clickable node whose
     * children say "Marc", "12:41", "how are you"; the first part is the title.
     */
    val parts: List<String> = if (text.isBlank()) emptyList() else listOf(text),
    val viewId: String = "",
    val bounds: Bounds? = null,
    val selected: Boolean = false,
    val focused: Boolean = false,
    val checked: Boolean? = null,
) {
    val label: String
        get() = when {
            text.isBlank() -> contentDescription
            contentDescription.isBlank() || contentDescription == text -> text
            else -> "$text / $contentDescription"
        }

    /** What a person would call this element: its title, or its description. */
    val title: String get() = parts.firstOrNull().orEmpty().ifBlank { contentDescription }

    /** "send" for "com.whatsapp:id/send". Resource names do not change with the phone's language. */
    val idName: String get() = viewId.substringAfterLast('/')

    val role: String
        get() = when {
            editable -> "field"
            checked != null -> "switch"
            clickable && className.endsWith("Button") -> "button"
            clickable -> "item"
            scrollable -> "list"
            else -> "text"
        }
}

/** One look at the phone: the foreground app and its compacted tree. */
data class Screen(
    val nodes: List<UiNode>,
    val packageName: String = "",
    val appLabel: String = "",
    val keyboardUp: Boolean = false,
    val width: Int = 0,
    val height: Int = 0,
    /** Capture number. Node handles are only valid for the newest capture. */
    val stamp: Long = 0,
    /** The uncompacted tree, kept so a failed step can be exported as a replay fixture. */
    val raw: RawNode? = null,
) {
    fun node(id: Int): UiNode? = nodes.firstOrNull { it.id == id }

    /** The smallest tappable node under a screen point, for models that answer in coordinates. */
    fun nodeAt(x: Int, y: Int): UiNode? = nodes
        .filter { (it.clickable || it.editable) && it.bounds?.contains(x, y) == true }
        .minByOrNull { it.bounds!!.area }

    companion object {
        val EMPTY = Screen(emptyList())
    }
}

data class AppEntry(
    val label: String,
    val packageName: String,
    val activityName: String = "",
)

sealed class AgentAction {
    abstract val tool: String
    abstract val args: Map<String, String>

    fun display(): String = when (this) {
        is Tap -> "tap($nodeId)"
        is TapPoint -> "tapPoint($x, $y)"
        is Scroll -> "scroll($direction)"
        is Type -> "type($nodeId, $text)"
        is Back -> "back()"
        is OpenApp -> "openApp($name)"
        is OpenSettings -> "openSettings($intentAction)"
        is Answer -> "answer($text)"
    }

    data class Tap(val nodeId: Int) : AgentAction() {
        override val tool = "tap"
        override val args = mapOf("nodeId" to nodeId.toString())
    }

    /** A tap at screen pixels. Only for a coordinate model whose point is not on any node. */
    data class TapPoint(val x: Int, val y: Int) : AgentAction() {
        override val tool = "tap"
        override val args = mapOf("x" to x.toString(), "y" to y.toString())
    }

    data class Scroll(val direction: String) : AgentAction() {
        override val tool = "scroll"
        override val args = mapOf("direction" to direction)
    }

    data class Type(val nodeId: Int, val text: String) : AgentAction() {
        override val tool = "type"
        override val args = mapOf("nodeId" to nodeId.toString(), "text" to text)
    }

    data object Back : AgentAction() {
        override val tool = "back"
        override val args = emptyMap<String, String>()
    }

    data class OpenApp(val name: String) : AgentAction() {
        override val tool = "openApp"
        override val args = mapOf("name" to name)
    }

    data class OpenSettings(val intentAction: String) : AgentAction() {
        override val tool = "openSettings"
        override val args = mapOf("action" to intentAction)
    }

    data class Answer(val text: String) : AgentAction() {
        override val tool = "answer"
        override val args = mapOf("text" to text)
    }
}

data class StepLog(
    val command: String,
    val step: Int,
    val path: String,
    val action: String,
    val tool: String,
    val args: Map<String, String>,
    val ttftMs: Long,
    val totalMs: Long,
    val executed: Boolean,
    val pass: Boolean,
    val detail: String,
    /** Time spent waiting for the previous action to show up on screen. Not part of [totalMs]. */
    val waitMs: Long = 0,
    /** The model's exact output for this step, when a model decided it. */
    val raw: String = "",
    /** What the agent was looking at when it decided. */
    val screen: Screen? = null,
)

data class ExecResult(val ok: Boolean, val detail: String)

data class VisionAnswer(
    val text: String,
    val totalMs: Long,
    val error: String? = null,
)

interface DevicePort {
    fun observe(): Screen
    fun apps(): List<AppEntry>
    suspend fun execute(action: AgentAction, screen: Screen): ExecResult
    /** A JPEG of the screen, for a model that reads pixels. */
    suspend fun screenshot(): ByteArray? = null
}

/** One few-shot example, sent as a real user turn and a real model turn. */
data class Shot(val user: String, val model: String)

class ModelPrompt(
    val system: String,
    val shots: List<Shot>,
    val user: String,
    /** A regular expression the whole reply must match, for runtimes with constrained decoding. */
    val grammar: String? = null,
    val image: ByteArray? = null,
)

data class ModelOutput(
    val text: String,
    val ttftMs: Long,
    val totalMs: Long,
    val error: String? = null,
    val promptTokens: Int = 0,
    val outputTokens: Int = 0,
    val prefillTokensPerSec: Double = 0.0,
    val decodeTokensPerSec: Double = 0.0,
)

/**
 * The runtime seam: text (and optionally one image) in, text out. LiteRT-LM
 * implements it today; llama.cpp or an NPU runtime would implement the same
 * three members. What to say to a model and how to read its reply is a
 * [ModelFormat], which knows nothing about runtimes.
 */
interface TextModel {
    val id: String
    val ready: Boolean
    suspend fun generate(prompt: ModelPrompt): ModelOutput
}

interface VisionFallback {
    val configured: Boolean
    suspend fun ask(question: String, uiTree: String): VisionAnswer
}

object NoVision : VisionFallback {
    override val configured: Boolean = false
    override suspend fun ask(question: String, uiTree: String): VisionAnswer =
        VisionAnswer("", 0, "no vision key")
}

interface RunSignals {
    fun stopped(): Boolean
    /** Holds a write action for the cancel window. [preview] says what is about to happen. */
    suspend fun confirm(action: AgentAction, preview: String): Boolean
    fun overlay(title: String, subtitle: String, countdownSec: Int?)
}
