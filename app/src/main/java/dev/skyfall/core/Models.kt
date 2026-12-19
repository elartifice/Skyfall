package dev.skyfall.core

/**
 * Andy-Select v2 2B on CPU. The weights stay out of the APK.
 * A later backend implements [ActionModel] and leaves routing alone.
 */
object RoutingConfig {
    const val CONTEXT_TOKENS = 4096
    const val THREADS = 4
    /** Model steps per clause, including a retry when the screen did not change. */
    const val MAX_MODEL_STEPS = 5
    const val MODEL_FILE_NAME = "andy-select-v2-2b-Q4_K_M.gguf"
    /** The published Q4_K_M file. Anything smaller is a partial download. */
    const val MODEL_BYTES = 1_274_396_384L
    const val MIN_MODEL_BYTES = 1_000_000_000L
    const val MODEL_SHA256 = "afb36dcb994073a2009763c6964f4055e7db576922f7e32249170cb106a6441a"
}

object Paths {
    const val FAST = "fast-path"
    const val ANDY = "andy-select"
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
    val depth: Int = 0,
    val resourceId: String = "",
    val children: List<RawNode> = emptyList(),
    val windowId: Int = -1,
    val enabled: Boolean = true,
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
    val depth: Int = 0,
    val resourceId: String = "",
    val windowId: Int = -1,
    val enabled: Boolean = true,
    // Exact readback for comparing a draft after a hold. Never used in model prompts.
    val inputValue: String = "",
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
        is OpenPage -> "openPage($name)"
        is SearchMaps -> "Search Google Maps"
        is ComposeEvent -> "Prepare a calendar draft"
        is OpenSettings -> "openSettings($intentAction)"
        is Answer -> "answer($text)"
        is Done -> "done"
        is Home -> "home()"
    }

    /** One line for the developer trace. */
    fun traceLine(): String = when (this) {
        is Tap -> "tap $nodeId"
        is Scroll -> "scroll $direction"
        is Type -> if (nodeId == 0) "type $text" else "type $nodeId $text"
        is Back -> "back"
        is OpenApp -> "open_app $name"
        is OpenPage -> "open_page $name"
        is SearchMaps -> "search_maps"
        is ComposeEvent -> "compose_event"
        is OpenSettings -> "open_settings $intentAction"
        is Answer -> "answer $text"
        is Done -> "done"
        is Home -> "home"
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

    enum class Page(val title: String) { ALARMS("Alarms"), EVENT("New calendar event") }

    data class OpenPage(val page: Page) : AgentAction() {
        val name = page.title
        override val tool = "openApp"
        override val args = mapOf("name" to name)
    }

    data class SearchMaps(val query: String) : AgentAction() {
        override val tool = "openApp"
        override val args = mapOf("name" to "Google Maps")
    }

    data class ComposeEvent(val event: CalendarDraft.Ready) : AgentAction() {
        override val tool = "openApp"
        override val args = mapOf("name" to "Calendar")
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

    data object Home : AgentAction() {
        override val tool = "home"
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
    val forReview: Boolean = false,
    val failure: Failure? = null,
    val visionUse: VisionUse? = null,
    val vision: VisionTrace? = null,
)

data class ScreenHeader(
    val app: String = "",
    val screen: String = "",
    val keyboard: Boolean = false,
    val packageName: String = "",
    val hint: String = "",
    val manual: Boolean = false,
    val windowUnavailable: Boolean = false,
    val inspectedNodes: Int = 0,
    val treeLimited: Boolean = false,
    val protectedContent: Boolean = false,
)

data class ScreenSnap(
    val nodes: List<UiNode>,
    val header: ScreenHeader = ScreenHeader(),
)

data class ExecResult(val ok: Boolean, val detail: String, val pendingReadback: Boolean = false)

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
    val failure: Failure? = null,
    val trace: VisionTrace? = null,
)

interface DevicePort {
    suspend fun react(target: MessageReaction.Target): ExecResult = ExecResult(false, "Reaction unavailable")
    suspend fun findContacts(spoken: String): List<SpokenContacts.Person>? = null
    suspend fun findOpenContacts(spoken: String): List<SpokenContacts.Person>? = findContacts(spoken)
    suspend fun currentContact(person: SpokenContacts.Person): Boolean = false
    suspend fun openProfile(person: SpokenContacts.Person): Boolean = false
    fun captureTree(): List<UiNode>
    fun wifiAnswer(nodes: List<UiNode>): String = WifiQuestion.answer(nodes, null)
    fun captureScreen(): ScreenSnap = ScreenSnap(captureTree())
    suspend fun execute(action: AgentAction, nodes: List<UiNode>): ExecResult
}

/**
 * Scores Andy-Select candidate strings. The caller applies the calibrated threshold.
 * Another runtime implements this and leaves routing alone.
 */
interface ActionModel {
    val ready: Boolean
    suspend fun score(prompt: String, continuations: List<String>): DoubleArray
}

interface VisionFallback {
    val configured: Boolean
    val navigationAdvice: Boolean get() = false
    suspend fun ask(question: String, uiTree: String): VisionAnswer
}

object NoVision : VisionFallback {
    override val configured: Boolean = false
    override suspend fun ask(question: String, uiTree: String): VisionAnswer =
        VisionAnswer("", 0, "no vision key")
}

interface RunSignals {
    fun intent(kind: CommandKind) {}
    fun position(index: Int) {}
    fun localSelection(nodes: Int, candidates: Int) {}
    fun advice(reason: AdviceDecision) {}
    fun stopped(): Boolean
    suspend fun confirm(action: AgentAction): Boolean
    fun overlay(title: String, subtitle: String, countdownSec: Int?)
}
