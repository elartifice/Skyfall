package dev.skyfall.core

/**
 * Knobs that keep Gemma 4 E2B inside a 12 GB phone and a 2 second fast path.
 * The LiteRT backend reads these instead of hard-coding a second copy.
 */
object RoutingConfig {
    const val DEFAULT_USE_GPU = false
    const val THINKING_ENABLED = false
    const val THINKING_TOKEN_BUDGET = 0
    const val MAX_OUTPUT_TOKENS = 96
    const val MAX_CONTEXT_TOKENS = 2048
    /** Gemma steps per clause, including a retry when the screen did not change. */
    const val MAX_MODEL_STEPS = 3
    const val SAMPLER_TOP_K = 8
    const val SAMPLER_TOP_P = 0.9
    const val SAMPLER_TEMPERATURE = 0.2
    const val SAMPLER_SEED = 7
    const val MODEL_FILE_NAME = "gemma-4-E2B-it.litertlm"
    /** Reject HTML error pages and truncated downloads. The real file is ~2.5 GB. */
    const val MIN_MODEL_BYTES = 100L * 1024L * 1024L
}

object Paths {
    const val FAST = "fast-path"
    const val GEMMA = "gemma-4-e2b"
    const val VLM = "vlm-fallback"
}

data class Bounds(
    val left: Int = 0,
    val top: Int = 0,
    val right: Int = 0,
    val bottom: Int = 0,
) {
    val isEmpty: Boolean get() = right <= left || bottom <= top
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
    val selected: Boolean = false,
    val checked: Boolean = false,
    val focused: Boolean = false,
    val checkable: Boolean = false,
    val bounds: Bounds = Bounds(),
    val listRow: Boolean = false,
    val children: List<RawNode> = emptyList(),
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
    val role: String = "text",
    val selected: Boolean = false,
    val checked: Boolean = false,
    val focused: Boolean = false,
    val bounds: Bounds = Bounds(),
) {
    val label: String
        get() = when {
            editable && text.isNotBlank() -> text
            text.isBlank() -> contentDescription
            contentDescription.isBlank() || contentDescription == text -> text
            else -> text
        }
}

sealed class AgentAction {
    abstract val tool: String
    abstract val args: Map<String, String>

    fun display(): String = when (this) {
        is Tap -> "tap($nodeId)"
        is Scroll -> "scroll($direction)"
        is Type -> "type($nodeId, $text)"
        is Back -> "back()"
        is OpenApp -> "openApp($name)"
        is OpenSettings -> "openSettings($intentAction)"
        is Answer -> "answer($text)"
        is Done -> "done"
    }

    /** One line in the same shape Gemma is asked to emit. */
    fun traceLine(): String = when (this) {
        is Tap -> "tap $nodeId"
        is Scroll -> "scroll $direction"
        is Type -> if (nodeId == 0) "type $text" else "type $nodeId $text"
        is Back -> "back"
        is OpenApp -> "open_app $name"
        is OpenSettings -> "open_settings $intentAction"
        is Answer -> "answer $text"
        is Done -> "done"
    }

    data class Tap(val nodeId: Int) : AgentAction() {
        override val tool = "tap"
        override val args = mapOf("nodeId" to nodeId.toString())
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

    /** The command is already done. The executor does not touch the screen. */
    data object Done : AgentAction() {
        override val tool = "done"
        override val args = emptyMap<String, String>()
    }
}

data class ParsedToolCall(
    val name: String,
    val arguments: Map<String, String>,
)

data class ParseOutcome(
    val calls: List<ParsedToolCall>,
    val syntaxOk: Boolean,
    val error: String? = null,
) {
    val jsonValid: Boolean get() = syntaxOk && calls.isNotEmpty()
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
    val prompt: String = "",
    val raw: String = "",
    val parsed: String = "",
)

data class ScreenHeader(
    val app: String = "",
    val screen: String = "",
    val keyboard: Boolean = false,
    val packageName: String = "",
    val hint: String = "",
)

data class ScreenSnap(
    val nodes: List<UiNode>,
    val header: ScreenHeader = ScreenHeader(),
)

data class ExecResult(val ok: Boolean, val detail: String)

data class ModelResponse(
    val text: String,
    val calls: List<ParsedToolCall>,
    val jsonValid: Boolean,
    val ttftMs: Long,
    val totalMs: Long,
    val error: String? = null,
)

data class VisionAnswer(
    val text: String,
    val totalMs: Long,
    val error: String? = null,
)

interface DevicePort {
    fun captureTree(): List<UiNode>
    fun captureScreen(): ScreenSnap = ScreenSnap(captureTree())
    suspend fun execute(action: AgentAction, nodes: List<UiNode>): ExecResult
}

interface AgentModelBackend {
    val ready: Boolean
    suspend fun complete(system: String, user: String): ModelResponse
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
    suspend fun confirm(action: AgentAction): Boolean
    fun overlay(title: String, subtitle: String, countdownSec: Int?)
}
