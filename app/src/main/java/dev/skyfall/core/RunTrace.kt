package dev.skyfall.core

/**
 * Reportable facts only. Never put free text, package/resource names, node IDs,
 * notification contents or identifiers on these types. LogExport owns the wire format.
 */
enum class CommandKind {
    OTHER, CHAT_POSITION, CHAT_NAME, CHAT_DRAFT, CALENDAR_TIME, CALENDAR_NAVIGATION, CALENDAR_DRAFT,
    SCREEN_QUESTION, OPEN_APP, TAP, TYPE, SEND, MAPS, CLOCK, REACTION, WIFI,
}
enum class ScreenArea { WHATSAPP, CALENDAR, MESSAGES, CLOCK, MAPS, SKYFALL, OTHER, UNAVAILABLE, MANUAL }
enum class ContactResult { UNAVAILABLE, NONE, UNIQUE, MULTIPLE }
enum class AdviceDecision {
    NOT_REQUESTED, DISABLED, NO_KEY, NOT_FIRST_STEP, SCREEN_CHANGED, INELIGIBLE,
    INPUT_VISIBLE, NO_VERIFIABLE_CONTROL, CAPTURE_REQUESTED,
}
enum class StopCause {
    BUTTON, SPOKEN_CANCEL, UNCLEAR_SPEECH, SCREEN_LOCKED, DISCONNECTED, MIC_UNAVAILABLE, MIC_TIMEOUT, NO_OVERLAY,
}
enum class Engine(val badge: String) { FAST("fast"), LOCAL("local"), GEMINI("gemini"), CLOUD("cloud") }

data class ChatFacts(
    val titleNodes: Int,
    val clickableRows: Int,
    val recognizedRows: Int,
    val chatsTab: Boolean?,
    val threadHeader: Boolean,
    val entry: Boolean,
    val canSelectVisible: Boolean,
    val searchButton: Boolean,
    val newChatButton: Boolean,
    val searchFocused: Boolean?,
    val searchEmpty: Boolean?,
)

data class ScreenFacts(
    val area: ScreenArea,
    val inspected: Int,
    val kept: Int,
    val labeled: Int,
    val resourceIds: Int,
    val controls: Int,
    val fields: Int,
    val keyboard: Boolean,
    val limited: Boolean,
    val protectedContent: Boolean,
    val mixedWindows: Boolean,
    val chat: ChatFacts?,
    val timePicker: Boolean?,
    val pickerRecognized: Boolean?,
    val newEventRecognized: Boolean?,
) {
    companion object {
        internal fun from(snap: ScreenSnap): ScreenFacts {
            val h = snap.header
            val n = snap.nodes
            val area = when {
                h.windowUnavailable -> ScreenArea.UNAVAILABLE
                h.packageName == "dev.skyfall" -> ScreenArea.SKYFALL
                h.manual -> ScreenArea.MANUAL
                ChatTargets.isWhatsApp(h.packageName) -> ScreenArea.WHATSAPP
                h.packageName == "com.google.android.calendar" -> ScreenArea.CALENDAR
                h.packageName == "com.google.android.apps.messaging" -> ScreenArea.MESSAGES
                h.packageName == "com.google.android.deskclock" -> ScreenArea.CLOCK
                h.packageName == "com.google.android.apps.maps" -> ScreenArea.MAPS
                else -> ScreenArea.OTHER
            }
            return ScreenFacts(
                area, h.inspectedNodes, n.size, n.count { it.label.isNotBlank() },
                n.count { it.resourceId.isNotBlank() },
                n.count { it.enabled && (it.clickable || it.editable || it.scrollable) },
                n.count { it.editable }, h.keyboard, h.treeLimited, h.protectedContent,
                n.any { it.packageName != h.packageName || it.windowId != n.first().windowId },
                if (area == ScreenArea.WHATSAPP) chatFacts(n) else null,
                if (area == ScreenArea.CALENDAR) n.any {
                    it.resourceId.contains("timepicker") || it.resourceId.contains("time_picker") ||
                        it.resourceId.substringAfterLast('/') in setOf("hours", "minutes", "input_hour", "input_minute", "radial_picker", "toggle_mode")
                } else null,
                if (area == ScreenArea.CALENDAR) CalendarControls.picker(n) != null else null,
                if (area == ScreenArea.CALENDAR) CalendarControls.newEvent(n, CalendarControls.Field.START) != null else null,
            )
        }

        private fun chatFacts(n: List<UiNode>): ChatFacts {
            val search = n.singleOrNull { it.editable && WhatsAppSearch.isSearchInput(it.packageName, it.resourceId) }
            val tab = n.firstOrNull { it.selected && it.resourceId.startsWith("TabBarButton_") }
            return ChatFacts(
                n.count { it.resourceId in setOf("conversations_row_contact_name", "conversation_row_contact_name",
                    "conversation_row_name", "contactpicker_row_name") },
                n.count { it.clickable && (it.role == "item" || it.resourceId.contains("row")) },
                ChatTargets.visibleCount(n), tab?.let { it.resourceId == "TabBarButton_Chats" },
                n.any { it.resourceId == "conversation_contact_name" }, n.any { it.resourceId == "entry" && it.editable },
                WhatsAppSearch.canSelectVisible(n), WhatsAppSearch.button(n) != null,
                WhatsAppSearch.newChatButton(n) != null, search?.focused, search?.inputValue?.isBlank(),
            )
        }
    }
}

data class RunTrace(
    val build: Long,
    val sdk: Int,
    val voice: Boolean,
    val kind: CommandKind,
    val durationMs: Long,
    val captureCount: Int,
    val screens: List<ScreenFacts>,
    val position: Int?,
    val contactWords: Int?,
    val contactMatch: ContactResult?,
    val profileOpened: Boolean?,
    val engines: List<Engine>,
    val localNodes: Int?,
    val candidates: Int?,
    val advice: AdviceDecision,
    val screenshotRequested: Boolean,
    val requestStarted: Boolean,
    val stopCause: StopCause?,
)

/** Main-thread command lifetime. No node, transcript or contact survives a callback. */
internal class RunRecorder(private val build: Long, private val sdk: Int, private val voice: Boolean) {
    private val screens = mutableListOf<ScreenFacts>()
    private val engines = mutableListOf(Engine.FAST)
    var kind = CommandKind.OTHER
    var captures = 0
    var position: Int? = null
    var contactWords: Int? = null
    var contactMatch: ContactResult? = null
    var profileOpened: Boolean? = null
    var localNodes: Int? = null
    var candidates: Int? = null
    var advice = AdviceDecision.NOT_REQUESTED
    var screenshotRequested = false
    var requestStarted = false
    var stopCause: StopCause? = null
    val badge: String get() = engines.last().badge

    fun engine(next: Engine) {
        if (next != engines.last()) engines += next
    }

    fun observe(snap: ScreenSnap) {
        captures++
        val facts = ScreenFacts.from(snap)
        if (facts == screens.lastOrNull()) return
        if (screens.size == 6) screens.removeAt(1)
        screens += facts
    }

    fun contacts(spoken: String, count: Int?) {
        contactWords = spoken.trim().split(Regex("""\s+""")).size.coerceAtMost(8)
        contactMatch = when (count) {
            null -> ContactResult.UNAVAILABLE
            0 -> ContactResult.NONE
            1 -> ContactResult.UNIQUE
            else -> ContactResult.MULTIPLE
        }
    }

    fun finish(elapsed: Long) = RunTrace(
        build, sdk, voice, kind, elapsed, captures, screens.toList(), position, contactWords, contactMatch,
        profileOpened, engines.toList(), localNodes, candidates, advice, screenshotRequested, requestStarted, stopCause,
    )
}
