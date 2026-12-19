package dev.skyfall.agent

import dev.skyfall.core.AlarmTargets
import dev.skyfall.core.AdviceDecision
import dev.skyfall.core.CalendarCommands
import dev.skyfall.core.CalendarDraft
import dev.skyfall.core.ChatTargets
import dev.skyfall.core.CommandKind
import dev.skyfall.core.DraftCommands
import dev.skyfall.core.ScreenQuestions
import dev.skyfall.core.ActionModel
import dev.skyfall.core.AgentAction
import dev.skyfall.core.AndySelect
import dev.skyfall.core.DevicePort
import dev.skyfall.core.ExecResult
import dev.skyfall.core.FastPath
import dev.skyfall.core.Failure
import dev.skyfall.core.ManualScreens
import dev.skyfall.core.MessageReaction
import dev.skyfall.core.MapsSearch
import dev.skyfall.core.StopwatchCommands
import dev.skyfall.core.Paths
import dev.skyfall.core.RoutingConfig
import dev.skyfall.core.RunSignals
import dev.skyfall.core.ScreenSnap
import dev.skyfall.core.StandardEval
import dev.skyfall.core.StepLog
import dev.skyfall.core.UiNode
import dev.skyfall.core.UiTreeCompactor
import dev.skyfall.core.VisionFallback
import dev.skyfall.core.SpokenContacts
import dev.skyfall.core.WhatsAppOpen
import dev.skyfall.core.WhatsAppSearch
import dev.skyfall.core.WhatsAppDraft
import dev.skyfall.core.WifiQuestion
import dev.skyfall.core.WriteActionSafeguard
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import java.time.ZoneId

class SkyfallAgent(
    private val port: DevicePort,
    private val model: ActionModel,
    private val vision: VisionFallback,
    private val signals: RunSignals,
    private val settle: Boolean = true,
    private val maxModelSteps: Int = 1,
) {
    suspend fun run(utterance: String): List<StepLog> {
        val command = utterance.trim()
        if (command.isEmpty()) return emptyList()
        // Literal drafts and searches must not be interpreted as sequences of commands.
        val isDraft = WhatsAppDraft.isRequest(utterance)
        val position = if (isDraft) null else WhatsAppOpen.ordinal(command)
        val openName = if (isDraft || position != null) null else WhatsAppOpen.recipient(command, false)
        val explicitPosition = position != null && WhatsAppOpen.explicitLookup(command)
        when {
            isDraft -> signals.intent(CommandKind.CHAT_DRAFT)
            explicitPosition -> signals.intent(CommandKind.CHAT_POSITION)
            openName != null || WhatsAppOpen.explicitLookup(command) -> signals.intent(CommandKind.CHAT_NAME)
        }
        val event = if (isDraft) CalendarDraft.Unrelated else CalendarDraft.parse(utterance)
        val mapsRequest = MapsSearch.isRequest(utterance) && !isDraft
        val wifi = WifiQuestion.matches(command)
        val single = isDraft || openName != null || explicitPosition || event != CalendarDraft.Unrelated || mapsRequest || wifi
        val clauses = if (single) listOf(command) else FastPath.splitClauses(command)
        // Check the whole request before the general "open X and Y" splitter can
        // reinterpret a second person's name as an app. Preserve explicit chat steps.
        if (!single && WhatsAppOpen.explicitLookup(command) &&
            !ChatTargets.isChatRequest(clauses.getOrNull(1) ?: clauses.firstOrNull().orEmpty())) {
            return listOf(failed(command, 1, Paths.FAST, "Please name one person on WhatsApp.", failure = Failure.CONTACT_REQUEST))
        }
        if (clauses.size > 1 && clauses.any {
                MapsSearch.isRequest(it) || WhatsAppDraft.isRequest(it) || WhatsAppOpen.explicitLookup(it) ||
                    CalendarDraft.parse(it) != CalendarDraft.Unrelated || WifiQuestion.matches(it)
            }) {
            return listOf(failed(command, 1, Paths.FAST, "Please ask for that task by itself."))
        }
        val steps = ArrayList<StepLog>()
        var last = ""
        var contact: String? = null
        var draft: UiNode? = null
        var composing = false
        for ((index, clause) in clauses.withIndex()) {
            if (signals.stopped()) break
            var snap = port.captureScreen()
            if (settle && snap.nodes.isEmpty() && !snap.header.manual) {
                // App transitions can briefly expose no application window at all.
                for (attempt in 1..4) {
                    if (signals.stopped()) return steps
                    delay(90)
                    snap = port.captureScreen()
                    if (snap.nodes.isNotEmpty() || snap.header.manual) break
                }
            }
            if (single && !canLaunch(snap)) {
                return listOf(failed(command, 1, Paths.FAST, ManualScreens.MESSAGE))
            }
            if (index == 0 && !isDraft && openName == null && canLaunch(snap) &&
                CalendarCommands.requested(command, snap)) {
                signals.intent(CommandKind.CALENDAR_TIME)
                return CalendarCommands.run(command, snap, port, signals)
            }
            if (clauses.size == 1 && canLaunch(snap)) {
                if (isDraft) {
                    val request = WhatsAppDraft.parse(utterance) ?: return listOf(
                        failed(command, 1, Paths.FAST, "Name one person on WhatsApp and dictate a message to review.", failure = Failure.CONTACT_REQUEST))
                    return whatsapp(command, snap, request.recipient, request.text)
                }
                val inWhatsApp = !single && (snap.header.packageName == "com.whatsapp" ||
                    snap.nodes.any { it.packageName == "com.whatsapp" })
                if (position != null && (explicitPosition || inWhatsApp)) {
                    signals.intent(CommandKind.CHAT_POSITION)
                    signals.position(position)
                    return whatsappPosition(command, snap, position)
                }
                val named = openName ?: if (inWhatsApp) WhatsAppOpen.recipient(command, true) else null
                if (named != null) return whatsapp(command, snap, named, null)
                if (inWhatsApp && WhatsAppOpen.contextualLookup(command)) {
                    signals.intent(CommandKind.CHAT_NAME)
                    return listOf(failed(command, 1, Paths.FAST, "Please name one person on WhatsApp.",
                        failure = Failure.CONTACT_REQUEST))
                }
                if (inWhatsApp && WhatsAppSearch.canSelectVisible(snap.nodes)) {
                    // A generic tap by label can match a message preview or an avatar. Resolve
                    // the visible name (including namesakes) before FastPath considers either.
                    WhatsAppOpen.contextualFullName(command)?.let { name ->
                        if (ChatTargets.visibleMatches(name, snap.nodes).isNotEmpty() ||
                            FastPath.match(command, snap.nodes) !is AgentAction.OpenApp) {
                            return whatsapp(command, snap, name, null)
                        }
                    }
                }
                if (event != CalendarDraft.Unrelated) signals.intent(CommandKind.CALENDAR_DRAFT)
                if (event is CalendarDraft.Declined) {
                    return listOf(failed(command, 1, Paths.FAST,
                        "Name one event for today or tomorrow with a start and end time, including AM or PM."))
                }
                if (event is CalendarDraft.Ready) {
                    if (snap.header.packageName.isBlank()) {
                        return listOf(failed(command, 1, Paths.FAST, "I couldn't verify the current screen."))
                    }
                    return listOf(act(command, 1, Paths.FAST, AgentAction.ComposeEvent(event), snap, Trace()))
                }
                if (wifi || WifiQuestion.isWifiSettings(snap.nodes) && ScreenQuestions.isOverview(command)) {
                    signals.intent(CommandKind.WIFI)
                    return listOf(act(command, 1, Paths.FAST, AgentAction.Answer(port.wifiAnswer(snap.nodes)), snap, Trace()))
                }
                if (mapsRequest) {
                    signals.intent(CommandKind.MAPS)
                    if (snap.header.packageName.isBlank()) {
                        return listOf(failed(command, 1, Paths.FAST, "I couldn't verify the current screen."))
                    }
                    val query = MapsSearch.query(utterance)
                        ?: return listOf(failed(command, 1, Paths.FAST, "Please name one place to find on Google Maps."))
                    return listOf(act(command, 1, Paths.FAST, AgentAction.SearchMaps(query), snap, Trace()))
                }
                val alarm = AlarmTargets.needsClock(clause, snap.nodes, snap.header.packageName)
                val stopwatch = StopwatchCommands.needsStopwatch(clause)
                if (alarm || stopwatch) {
                    signals.intent(CommandKind.CLOCK)
                    snap = prepareClock(command, snap, steps, alarm) ?: return steps
                }
            }
            if (index == 0 && FastPath.isSend(clause)) signals.intent(CommandKind.SEND)
            val isWrite = DraftCommands.isType(clause) || FastPath.isSend(clause) || FastPath.isPost(clause)
            if (isWrite && contact != null && !ChatTargets.matchesThread(contact, snap.nodes)) {
                steps += failed(command, steps.size + 1, Paths.FAST, "I couldn't verify the chat name. Nothing was sent.")
                break
            }
            if (composing && isWrite && !DraftCommands.isPostEditor(snap.nodes)) {
                steps += failed(command, steps.size + 1, Paths.FAST, "Open the X post editor first.")
                break
            }
            if (draft != null && (FastPath.isSend(clause) || FastPath.isPost(clause)) &&
                !sameDraft(draft, snap.nodes)) {
                steps += failed(command, steps.size + 1, Paths.FAST, "The draft changed. Nothing was sent.")
                break
            }
            val produced = runClause(command, clause, last, steps.size, snap)
            if (produced.isEmpty()) break
            steps += produced
            val step = produced.last()
            last = step.parsed.ifBlank { step.action }
            if (!step.executed || step.tool == "answer") break
            if (ChatTargets.isChatRequest(clause)) {
                val id = step.args["nodeId"]?.toIntOrNull()
                contact = id?.let { ChatTargets.titleFor(it, snap.nodes) } ?: break
            }
            if (DraftCommands.isCompose(clause)) composing = true
            if (step.tool == "type") {
                val id = step.args["nodeId"]?.toIntOrNull()
                draft = snap.nodes.singleOrNull { it.id == id }?.copy(inputValue = step.args["text"].orEmpty())
                    ?: break
            }
            if (settle && index < clauses.lastIndex) {
                val next = clauses[index + 1]
                if (step.tool == "scroll") delay(320)
                if (step.tool in setOf("openApp", "tap", "type", "openSettings", "back")) {
                    awaitNextClause(next)
                }
            }
        }
        return steps
    }

    private fun whatsappThreadHint(screen: ScreenSnap): String? {
        if (screen.nodes.any { it.packageName != "com.whatsapp" } ||
            screen.nodes.none { it.resourceId.substringAfterLast('/') == "conversation_contact_name" }) return null
        return "A conversation is already open. Go back to WhatsApp Chats and ask again."
    }

    /** A position is meaningful only on Chats, never in search, a contact picker or a conversation. */
    private suspend fun whatsappPosition(command: String, initial: ScreenSnap, index: Int): List<StepLog> {
        val steps = mutableListOf<StepLog>()
        var current = initial
        fun stop() = steps + failed(command, steps.size + 1, Paths.FAST,
            whatsappThreadHint(current) ?: "I couldn't verify that position. Open WhatsApp Chats and choose a visible chat.",
            failure = Failure.WHATSAPP_NOT_READY)
        if (initial.header.packageName != "com.whatsapp" && initial.nodes.none { it.packageName == "com.whatsapp" }) {
            val launch = act(command, 1, Paths.FAST, AgentAction.OpenApp("WhatsApp"), current, Trace())
            steps += launch
            if (!launch.executed || signals.stopped()) return steps
            awaitCheck(5_000) { ChatTargets.visiblePosition(index, it) != null }
            if (signals.stopped()) return steps
            current = port.captureScreen()
        }
        if (!canLaunch(current) || current.header.treeLimited ||
            current.header.packageName !in setOf("", "com.whatsapp")) return stop()
        val row = ChatTargets.visiblePosition(index, current.nodes) ?: return stop()
        val title = ChatTargets.visibleTitleFor(row.nodeId, current.nodes) ?: return stop()
        if (signals.stopped()) return steps
        // The device rebinds this exact row and its ordered siblings again immediately before tapping.
        val tap = act(command, steps.size + 1, Paths.FAST, row, current, Trace())
        if (tap.executed && !awaitCheck { ChatTargets.openedPosition(title, it) }) {
            return steps + tap.copy(executed = false, pass = false, failure = Failure.WHATSAPP_THREAD_UNVERIFIED,
                detail = "I couldn't verify the opened conversation. Check WhatsApp.")
        }
        return steps + if (tap.executed) tap.copy(detail = "WhatsApp · #$index") else tap
    }

    private suspend fun whatsapp(
        command: String,
        initial: ScreenSnap,
        spoken: String,
        body: String?,
    ): List<StepLog> {
        val steps = mutableListOf<StepLog>()
        val started = System.nanoTime()
        fun stop(code: Failure, reason: String): List<StepLog> {
            val previous = steps.sumOf { it.totalMs }
            val elapsed = ((System.nanoTime() - started) / 1_000_000L - previous).coerceAtLeast(0)
            return steps + failed(command, steps.size + 1, Paths.FAST, reason, failure = code).copy(totalMs = elapsed)
        }
        var current = initial
        signals.intent(if (body == null) CommandKind.CHAT_NAME else CommandKind.CHAT_DRAFT)
        val contacts = if (body == null) port.findOpenContacts(spoken) else port.findContacts(spoken)
        if (signals.stopped()) return steps
        if (contacts != null && contacts.size > 1) {
            return stop(Failure.CONTACT_AMBIGUOUS, "More than one contact matches. Please say their full name.")
        }
        val person = contacts?.singleOrNull()
        val name = person?.name ?: spoken
        val request = WhatsAppDraft.Request(name, body.orEmpty())
        fun thread(nodes: List<UiNode>, title: String): Boolean =
            if (body == null) ChatTargets.opened(title, nodes)
            else nodes.all { it.packageName == "com.whatsapp" } && ChatTargets.matchesThread(title, nodes)

        suspend fun perform(action: AgentAction, recipient: String? = null): Boolean {
            if (signals.stopped()) return false
            val result = act(command, steps.size + 1, Paths.FAST, action, current, Trace(),
                recipient = recipient, contact = person)
            steps += result
            return result.executed && !signals.stopped()
        }

        suspend fun refresh(ready: (List<UiNode>) -> Boolean): Boolean {
            // Cold launches and WhatsApp contact search can outlast the fast-path scoring budget.
            awaitCheck(5_000, ready)
            if (signals.stopped()) return false
            current = port.captureScreen()
            return canLaunch(current) && current.header.packageName in setOf("", "com.whatsapp") &&
                current.nodes.isNotEmpty() && current.nodes.all { it.packageName == "com.whatsapp" } && ready(current.nodes)
        }

        fun visible(nodes: List<UiNode>): AgentAction.Tap? {
            if (body == null) return ChatTargets.openingRow(name, person != null, nodes)
            if (!WhatsAppSearch.canSelectVisible(nodes)) return null
            val row = request.match(nodes) ?: return null
            val title = ChatTargets.titleFor(row.nodeId, nodes) ?: return null
            return row.takeIf { person == null || title.equals(name, ignoreCase = true) }
        }

        fun changed() = stop(Failure.CONTACT_CHANGED, "The contact or screen changed. Please ask again.")
        fun searchUnavailable() = stop(Failure.WHATSAPP_SEARCH_UNAVAILABLE,
            "Open WhatsApp Chats or New chat with an empty search field and try again.")
        fun canSearch(nodes: List<UiNode>) = WhatsAppSearch.button(nodes) != null ||
            WhatsAppSearch.field(nodes, name) != null
        fun canNavigate(nodes: List<UiNode>) = visible(nodes) != null ||
            body == null && ChatTargets.visibleCount(nodes) > 0 ||
            canSearch(nodes) || WhatsAppSearch.newChatButton(nodes) != null
        val unavailable = "I couldn't verify the WhatsApp chat. Nothing was typed in a conversation."
        // A unique local match can navigate immediately. Resolve the same identity again
        // before opening and before writing, even when speech omitted part of the name.
        if (person != null && !name.equals(spoken, true)) {
            signals.overlay("Working", "Open $name in WhatsApp", null)
        }
        if (person != null) {
            if (!port.currentContact(person) || signals.stopped()) return changed()
            current = port.captureScreen()
            if (!canLaunch(current) || initial.header.packageName != current.header.packageName) return changed()
        }
        var title = name
        val start = System.nanoTime()
        if (body != null || !thread(current.nodes, name)) {
            // Prefer a uniquely bound WhatsApp profile to a similarly named chat or search hit.
            val opened = person != null && port.openProfile(person)
            if (signals.stopped()) return steps
            if (opened && refresh { thread(it, name) }) {
                steps += step(command, 1, Paths.FAST, AgentAction.OpenApp("WhatsApp"), 0, 0,
                    start, ExecResult(true, "WhatsApp"), Trace())
            } else {
                // An accepted profile intent sometimes lands on Chats instead of a thread.
                // Never recover by navigating out of an unexpected conversation or another app.
                if (opened && (signals.stopped() || !canLaunch(current) ||
                        current.header.packageName != "com.whatsapp" || !canNavigate(current.nodes))) {
                    return stop(Failure.WHATSAPP_PROFILE_UNVERIFIED, whatsappThreadHint(current) ?: unavailable)
                }
                if (current.header.packageName != "com.whatsapp" && current.nodes.none { it.packageName == "com.whatsapp" }) {
                    if (!perform(AgentAction.OpenApp("WhatsApp"))) return steps
                    if (!refresh { canNavigate(it) || thread(it, name) }) return stop(Failure.WHATSAPP_NOT_READY,
                        whatsappThreadHint(current) ?: "I couldn't see WhatsApp Chats. Open the Chats tab and try again.")
                }
                val row = visible(current.nodes)
                if (row != null) {
                    title = ChatTargets.titleFor(row.nodeId, current.nodes) ?: return changed()
                    if (!perform(row)) return steps
                } else if (body != null || !thread(current.nodes, name)) {
                    if (body == null) whatsappThreadHint(current)?.let { return stop(Failure.WHATSAPP_NOT_READY, it) }
                    // Without a resolved contact, don't type a guessed name or resolve ambiguous visible rows.
                    if (person == null) {
                        if (contacts == null) return stop(Failure.CONTACTS_UNAVAILABLE,
                            "I can't find one visible chat. Check Contacts access in Skyfall Settings.")
                        return stop(Failure.CONTACT_NOT_FOUND,
                            "I couldn't find one saved contact. Try the full name or open WhatsApp Chats.")
                    }
                    if (!canSearch(current.nodes)) {
                        val picker = WhatsAppSearch.newChatButton(current.nodes) ?: return searchUnavailable()
                        if (!perform(picker)) return steps
                        if (!refresh { WhatsAppSearch.isContactPicker(it) && canSearch(it) }) return searchUnavailable()
                    }
                    val button = WhatsAppSearch.button(current.nodes)
                    if (button != null) {
                        if (!perform(button)) return steps
                        if (!refresh { WhatsAppSearch.field(it, name) != null }) return searchUnavailable()
                    }
                    val search = WhatsAppSearch.field(current.nodes, name)
                        ?: return searchUnavailable()
                    if (!perform(search)) return steps
                    val found = if (refresh { WhatsAppSearch.result(it, name) != null }) {
                        WhatsAppSearch.result(current.nodes, name)
                    } else null
                    if (found == null) return stop(Failure.WHATSAPP_RESULT_UNVERIFIED,
                        "I couldn't verify one matching person in WhatsApp. Check the results.")
                    if (!perform(found)) return steps
                }
                if (!refresh { thread(it, title) }) return stop(Failure.WHATSAPP_THREAD_UNVERIFIED, unavailable)
            }
        }
        if (person != null && !port.currentContact(person)) return changed()
        if (body == null) {
            if (steps.isEmpty()) perform(AgentAction.Done)
            return steps
        }
        val draft = request.draft(current.nodes)
            ?: return stop(Failure.WHATSAPP_DRAFT_UNAVAILABLE, "I need an empty WhatsApp message field. Nothing was typed.")
        perform(draft, title)
        return steps
    }

    private fun canLaunch(screen: ScreenSnap): Boolean =
        !ManualScreens.isSystemPrompt(screen.header.packageName) &&
            (!screen.header.manual || screen.header.packageName == "dev.skyfall")

    /** Only open Clock for a specific request. Resolve every control against the new live window. */
    private suspend fun prepareClock(
        command: String,
        initial: ScreenSnap,
        steps: MutableList<StepLog>,
        alarm: Boolean,
    ): ScreenSnap? {
        var current = initial
        suspend fun perform(action: AgentAction): Boolean {
            val result = act(command, steps.size + 1, Paths.FAST, action, current, Trace())
            steps += result
            return result.executed && !signals.stopped()
        }
        fun tab(nodes: List<UiNode>) = nodes.singleOrNull {
            it.packageName == "com.google.android.deskclock" && it.resourceId == "tab_menu_stopwatch" && it.enabled
        }
        if (alarm) {
            if (!perform(AgentAction.OpenPage(AgentAction.Page.ALARMS))) return null
            awaitCheck { AlarmTargets.match(command, it) != null }
        } else {
            if (tab(current.nodes) == null) {
                if (!perform(AgentAction.OpenApp("com.google.android.deskclock"))) return null
                awaitCheck { tab(it) != null }
                current = port.captureScreen()
            }
            val stopwatch = tab(current.nodes)
            if (stopwatch != null && !stopwatch.selected && stopwatch.clickable && canLaunch(current)) {
                if (!perform(AgentAction.Tap(stopwatch.id))) return null
                awaitCheck { StopwatchCommands.match(command, it) != null }
            }
        }
        return if (signals.stopped()) null else port.captureScreen()
    }

    private suspend fun runClause(
        command: String,
        clause: String,
        history: String,
        already: Int,
        initial: ScreenSnap,
    ): List<StepLog> {
        val out = ArrayList<StepLog>()
        fun index() = already + out.size + 1
        var note = history
        var modelSteps = 0
        var snap = initial
        if (snap.header.manual || ManualScreens.isSystemPrompt(snap.header.packageName)) {
            // Commands entered inside Skyfall may launch an app, but cannot press
            // Skyfall's own switches, update button or permission prompts.
            val launch = FastPath.match(clause, emptyList())
            if (snap.header.packageName != "dev.skyfall" || launch !is AgentAction.OpenApp &&
                launch !is AgentAction.OpenSettings && launch !is AgentAction.OpenPage) {
                return listOf(failed(command, index(), Paths.FAST, ManualScreens.MESSAGE))
            }
        }
        if (MessageReaction.requested(clause) && snap.header.packageName == "com.google.android.apps.messaging") {
            signals.intent(CommandKind.REACTION)
            val target = MessageReaction.target(snap.nodes)
                ?: return listOf(failed(command, index(), Paths.FAST, "Open a conversation with a visible incoming text."))
            val tap = AgentAction.Tap(target.message.id)
            signals.overlay("Countdown", "React 👍 to ${target.sender} in Messages", 5)
            if (!signals.confirm(tap) || signals.stopped()) return listOf(failed(command, index(), Paths.FAST, "cancelled"))
            val started = System.nanoTime()
            val fresh = port.captureScreen()
            if (fresh.header.manual || fresh.header.packageName != snap.header.packageName ||
                MessageReaction.target(fresh.nodes) != target || signals.stopped()) {
                return listOf(failed(command, index(), Paths.FAST, "The conversation changed. Reaction cancelled."))
            }
            signals.overlay("Working", "Thumbs up", null)
            return listOf(step(command, index(), Paths.FAST, tap, 0, 0, started, port.react(target), Trace()))
        }
        if (ScreenQuestions.isQuestion(clause)) {
            return listOf(ScreenQuestions.answer(command, clause, snap, index(), vision, signals))
        }
        val fast = FastPath.match(clause, snap.nodes)
        if (fast != null) {
            val seen = Trace(prompt = fastTrace(snap), parsed = fast.traceLine())
            val attempted = act(command, index(), Paths.FAST, fast, snap, seen, clause = clause)
            if (attempted.executed && AlarmTargets.isRequest(clause) && fast is AgentAction.Tap) {
                val verified = awaitCheck { AlarmTargets.isSatisfied(clause, snap.nodes, it) }
                if (!verified) return listOf(attempted.copy(
                    executed = false, pass = false, detail = "I couldn't verify that alarm. Check Clock.",
                ))
            }
            // Never hand a failed write, dismissed hold or stale target to another executor.
            if (!missed(attempted) || fast !is AgentAction.OpenApp) return listOf(attempted)
            if (FastPath.isAppName(fast.name) || snap.header.packageName == "dev.skyfall") return listOf(attempted)
            // Only reinterpret a bare full name after Android ruled out an installed app.
            if (already == 0 && command.equals(clause, true) && snap.header.packageName == "com.whatsapp" &&
                attempted.detail.startsWith("no app named ")) {
                WhatsAppOpen.contextualFullName(command)?.let { name ->
                    return whatsapp(command, snap, name, null)
                }
            }
            val tap = FastPath.visibleTap(fast.name, snap.nodes)
            if (tap != null) {
                return listOf(act(command, index(), Paths.FAST, tap, snap, seen.copy(parsed = tap.traceLine())))
            }
        }
        val reason = when {
            StopwatchCommands.isControl(clause) -> "Check the stopwatch in Google Clock."
            AlarmTargets.isRequest(clause) -> "Open Alarms and name one visible alarm by time or position."
            ChatTargets.isChatRequest(clause) -> "I couldn't identify one chat. Try the full name or a position."
            DraftCommands.isCompose(clause) -> "I couldn't find the new post button. Open the X composer first."
            DraftCommands.isType(clause) -> "Tap the field you want to type in and try again."
            FastPath.isSend(clause) || FastPath.isPost(clause) -> "I couldn't find a unique send control for that draft."
            else -> null
        }
        if (reason != null) return listOf(failed(command, index(), Paths.FAST, reason, failure = Failure.NO_CONTROL))

        val limit = maxModelSteps.coerceIn(1, RoutingConfig.MAX_MODEL_STEPS)
        var previous = emptyList<dev.skyfall.core.AndySelect.Element>()
        var first = true
        while (modelSteps < limit) {
            if (signals.stopped()) break
            if (modelSteps > 0) {
                snap = port.captureScreen()
                if (snap.header.manual || ManualScreens.isSystemPrompt(snap.header.packageName)) {
                    out += failed(command, index(), Paths.FAST, ManualScreens.MESSAGE)
                    break
                }
            }
            modelSteps++
            val step = routeWithAndy(command, clause, snap, index(), note, previous, first)
            first = false
            previous = AndySelect.fromNodes(AndySelect.modelNodes(snap.nodes))
            out += step
            if (!step.executed) break
            if (!verify(step)) break
            if (settle) delay(250)
            val after = port.captureScreen()
            if (changed(snap.nodes, after.nodes) || satisfied(step, after.nodes)) break
            if (step.tool == "type") break
            note = "${step.parsed.ifBlank { step.action }} → no change"
        }
        return out
    }

    private fun verify(step: StepLog): Boolean =
        maxModelSteps > 1 && (step.tool == "tap" || step.tool == "type")

    private fun sameDraft(expected: UiNode, nodes: List<UiNode>): Boolean =
        nodes.singleOrNull { it.editable && it.windowId == expected.windowId &&
            it.packageName == expected.packageName && it.resourceId == expected.resourceId &&
            it.inputValue == expected.inputValue } != null

    private suspend fun awaitCheck(
        budgetMs: Long = StandardEval.FAST_PATH_BUDGET_MS,
        check: (List<UiNode>) -> Boolean,
    ): Boolean {
        val deadline = System.nanoTime() + budgetMs * 1_000_000L
        do {
            if (signals.stopped()) return false
            if (check(port.captureTree())) return true
            if (!settle) return false
            delay(100)
        } while (System.nanoTime() < deadline)
        return false
    }

    private suspend fun awaitNextClause(nextClause: String) {
        // Outside the 2s fast-path budget. Clock and Settings can take longer
        // than that before the next control is in the tree.
        val deadline = System.nanoTime() + 6_000_000_000L
        delay(120)
        do {
            if (signals.stopped()) return
            val nodes = port.captureTree()
            if (nodes.isNotEmpty() &&
                (FastPath.isScreenQuestion(nextClause) || FastPath.match(nextClause, nodes) != null)
            ) {
                return
            }
            delay(200)
        } while (System.nanoTime() < deadline)
    }

    private suspend fun routeWithAndy(
        command: String,
        clause: String,
        snap: ScreenSnap,
        stepIndex: Int,
        last: String,
        previous: List<AndySelect.Element>,
        first: Boolean,
    ): StepLog {
        suspend fun advice(): StepLog? {
            if (signals.stopped()) return null
            val skip = when {
                !first -> AdviceDecision.NOT_FIRST_STEP
                !vision.configured -> AdviceDecision.NO_KEY
                !vision.navigationAdvice -> AdviceDecision.DISABLED
                else -> null
            }
            if (skip != null) {
                signals.advice(skip)
                return null
            }
            // A model may take seconds. Never send the screen of an app opened in the meantime.
            val current = port.captureScreen()
            if (snap.header.packageName != current.header.packageName || snap.nodes != current.nodes) {
                signals.advice(AdviceDecision.SCREEN_CHANGED)
                return null
            }
            return ScreenQuestions.navigationAdvice(command, clause, current, stepIndex, vision, signals)
        }
        if (!model.ready) return advice() ?: failed(command, stepIndex, Paths.ANDY, "model not ready", failure = Failure.ANDY_NOT_READY)
        val nodes = AndySelect.modelNodes(snap.nodes)
        if (nodes.isEmpty() && snap.nodes.isNotEmpty()) {
            if (snap.nodes.none { it.enabled }) return failed(command, stepIndex, Paths.ANDY,
                "No controls are enabled on this screen.", failure = Failure.NO_CONTROL)
            return advice() ?: failed(command, stepIndex, Paths.ANDY, "Too many controls. Try naming a visible button.", failure = Failure.ANDY_TOO_MANY_CONTROLS)
        }
        val typed = FastPath.draftText(clause).orEmpty()
        val elements = AndySelect.fromNodes(nodes)
        val candidates = AndySelect.candidates(nodes, typed.ifBlank { null }, FastPath.openName(clause))
        val history = listOfNotNull(last.takeIf { it.isNotBlank() })
        val prompt = AndySelect.render(
            goal = clause,
            app = snap.header.packageName.ifBlank { snap.header.app },
            history = history,
            elements = elements,
            candidates = candidates,
            previous = previous.ifEmpty { null },
            first = first,
        )
        signals.localSelection(nodes.size, candidates.size)
        signals.overlay("Andy", clause, null)
        val started = System.nanoTime()
        val scores = try {
            model.score(prompt, candidates.map { it.json() })
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            val message = if (signals.stopped()) "stopped" else "Andy couldn't read this screen."
            return failed(command, stepIndex, Paths.ANDY, message, prompt = prompt,
                failure = if (signals.stopped()) Failure.CANCELLED else Failure.ANDY_INFERENCE)
                .copy(totalMs = (System.nanoTime() - started) / 1_000_000L)
        }
        val elapsed = (System.nanoTime() - started) / 1_000_000L
        if (signals.stopped()) return failed(command, stepIndex, Paths.ANDY, "stopped", prompt = prompt)
            .copy(totalMs = elapsed)
        val pick = AndySelect.decide(scores, candidates)
        val raw = buildString {
            append("confidence ")
            append("%.3f".format(pick.confidence))
            if (pick.candidate != null) append(" ").append(pick.candidate.json())
        }
        if (!pick.acted || pick.candidate == null) {
            if (pick.candidate != null) {
                advice()?.let { return it.copy(totalMs = elapsed + it.totalMs, prompt = prompt, raw = raw) }
            }
            val percent = "%.0f".format(pick.confidence * 100)
            val message = if (pick.candidate?.op == "handoff") {
                "Andy handed this step back."
            } else {
                "Andy isn't sure ($percent%), so nothing was tapped."
            }
            return failed(command, stepIndex, Paths.ANDY, message, prompt = prompt, raw = raw,
                failure = if (pick.candidate?.op == "handoff") Failure.ANDY_HANDOFF else Failure.ANDY_LOW_CONFIDENCE)
                .copy(totalMs = elapsed)
        }
        if (pick.candidate.op == "wait") {
            return failed(command, stepIndex, Paths.ANDY, "Andy wants to wait.", prompt = prompt, raw = raw, failure = Failure.ANDY_WAIT)
                .copy(totalMs = elapsed)
        }
        val action = AndySelect.toAction(pick.candidate, typed)
            ?: return failed(command, stepIndex, Paths.ANDY, "Andy isn't sure, so nothing was tapped.", prompt = prompt, raw = raw,
                failure = Failure.ANDY_LOW_CONFIDENCE).copy(totalMs = elapsed)
        if (last.endsWith("→ no change") && action != AgentAction.Done) {
            return failed(command, stepIndex, Paths.ANDY, "The screen didn't change. I stopped before tapping again.", prompt, raw)
        }
        return act(
            command,
            stepIndex,
            Paths.ANDY,
            action,
            snap,
            Trace(prompt, raw, action.traceLine()),
            modelMs = elapsed,
        )
    }

    private fun missed(step: StepLog): Boolean =
        !step.executed && step.detail != "cancelled" && step.detail != "stopped"

    private suspend fun act(
        command: String,
        stepIndex: Int,
        path: String,
        action: AgentAction,
        snap: ScreenSnap,
        trace: Trace,
        clause: String = "",
        ttftMs: Long = 0,
        modelMs: Long = 0,
        recipient: String? = null,
        contact: SpokenContacts.Person? = null,
    ): StepLog {
        val nodes = snap.nodes
        val started = System.nanoTime()
        val target = (action as? AgentAction.Tap)?.let { tap -> nodes.singleOrNull { it.id == tap.nodeId } }
        if (target != null && ManualScreens.manualControl(target)) {
            return failed(command, stepIndex, path, ManualScreens.MESSAGE)
        }
        if (target != null && WriteActionSafeguard.isPayment(target)) {
            return failed(command, stepIndex, path, "I can't make payments.")
        }
        if (target != null && WriteActionSafeguard.unnamedChange(target, clause)) {
            return failed(command, stepIndex, path, "Please name the action explicitly.")
        }
        // X uses the same "Post" label on the timeline and inside an editor. The
        // timeline exception must never apply to a draft or to a guessed model action.
        val openingComposer = target != null && path == Paths.FAST && DraftCommands.isCompose(clause) &&
            nodes.none { it.editable } && DraftCommands.composer(nodes) == action
        if (target != null && WriteActionSafeguard.isSubmission(target)) {
            val submit = FastPath.isSend(clause) || FastPath.isPost(clause)
            if (!submit && !openingComposer) return failed(command, stepIndex, path, "Please name the send or post action explicitly.")
        }
        // Removing the timer does not authorize the model to invent edits or submit actions.
        if (path == Paths.ANDY && WriteActionSafeguard.requiresExplicitRequest(action, nodes)) {
            return failed(command, stepIndex, path, "Please name the write action explicitly.")
        }
        var holdMs = 0L
        if (!openingComposer && WriteActionSafeguard.requiresConfirm(action, nodes)) {
            val preview = when {
                action is AgentAction.SearchMaps -> "Search Google Maps for “${action.query}”"
                target?.label.equals("Send", ignoreCase = true) && FastPath.isSend(clause) -> "Send message"
                target?.label.equals("Post", ignoreCase = true) && FastPath.isPost(clause) -> "Publish post"
                else -> "Tap ${target?.label?.ifBlank { target.resourceId } ?: "button"}"
            }
            signals.overlay("Countdown", preview, 5)
            val holdStart = System.nanoTime()
            val allowed = signals.confirm(action)
            holdMs = (System.nanoTime() - holdStart) / 1_000_000L
            if (!allowed || signals.stopped()) {
                return step(
                    command, stepIndex, path, action, ttftMs, modelMs, started,
                    ExecResult(false, "cancelled"),
                    trace,
                )
            }
        }
        if (signals.stopped()) {
            return step(
                command, stepIndex, path, action, ttftMs, modelMs, started,
                ExecResult(false, "stopped"),
                trace,
            )
        }
        if (contact != null && (!port.currentContact(contact) || signals.stopped())) {
            return failed(command, stepIndex, path, "The contact changed. Please ask again.", failure = Failure.CONTACT_CHANGED)
        }
        if (action is AgentAction.SearchMaps || action is AgentAction.ComposeEvent) {
            val fresh = port.captureScreen()
            if (!canLaunch(fresh) || fresh.header.packageName != snap.header.packageName) {
                return failed(command, stepIndex, path, "The screen changed. Request cancelled.", failure = Failure.SCREEN_CHANGED)
            }
            if (action is AgentAction.ComposeEvent &&
                (action.event.startMillis <= System.currentTimeMillis() || action.event.zoneId != ZoneId.systemDefault().id)) {
                return failed(command, stepIndex, path, "The time changed. Please ask again.")
            }
        }
        val result = when (action) {
            is AgentAction.Answer -> ExecResult(action.text.isNotBlank(), action.text)
            is AgentAction.Done -> ExecResult(true, "done")
            else -> {
                // WhatsApp's parent label includes the last message. Keep it out of the
                // floating bubble and receipt even when the row is tapped by name.
                val chatRow = target != null && target.packageName == "com.whatsapp" &&
                    ChatTargets.visibleTitleFor(target.id, nodes) != null
                val caption = if (chatRow) "WhatsApp" else target?.label?.takeIf { it.isNotBlank() } ?: action.display()
                signals.overlay(titleFor(path), caption, null)
                val executed = port.execute(action, nodes)
                if (chatRow && executed.ok) executed.copy(detail = "WhatsApp") else executed
            }
        }
        val checked = if (action is AgentAction.Type && (result.pendingReadback || recipient != null && result.ok)) {
            val expected = nodes.single { it.id == action.nodeId }.copy(inputValue = action.text)
            if (awaitCheck { sameDraft(expected, it) && (recipient == null || ChatTargets.matchesThread(recipient, it)) }) {
                ExecResult(true, if (recipient == null) action.text else "Draft ready in WhatsApp. Review before sending.")
            } else ExecResult(false, "I couldn't verify the text. Nothing was sent.")
        } else result
        val log = step(command, stepIndex, path, action, ttftMs, modelMs, started, checked, trace, holdMs)
        return if (log.executed && (recipient != null || action is AgentAction.ComposeEvent)) {
            log.copy(forReview = true)
        } else log
    }

    private fun step(
        command: String,
        stepIndex: Int,
        path: String,
        action: AgentAction,
        ttftMs: Long,
        modelMs: Long,
        started: Long,
        result: ExecResult,
        trace: Trace,
        holdMs: Long = 0,
    ): StepLog {
        val total = modelMs + ((System.nanoTime() - started) / 1_000_000L)
        val pass = result.ok && (path != Paths.FAST || total - holdMs < StandardEval.FAST_PATH_BUDGET_MS)
        val detail = when {
            action is AgentAction.Tap && result.ok -> result.detail.ifBlank { action.display() }
            else -> result.detail.ifBlank { action.display() }
        }
        return StepLog(
            command = command,
            step = stepIndex,
            path = path,
            action = action.display(),
            tool = action.tool,
            args = action.args,
            ttftMs = ttftMs,
            totalMs = total,
            executed = result.ok,
            pass = pass,
            detail = detail,
            failure = if (!result.ok && detail in setOf("stopped", "cancelled")) Failure.CANCELLED else null,
            prompt = trace.prompt,
            raw = trace.raw,
            parsed = trace.parsed.ifBlank { action.traceLine() },
        )
    }

    private fun failed(
        command: String,
        stepIndex: Int,
        path: String,
        detail: String,
        prompt: String = "",
        raw: String = "",
        failure: Failure = when (detail) {
            ManualScreens.MESSAGE -> Failure.MANUAL_SCREEN
            "cancelled", "stopped" -> Failure.CANCELLED
            else -> Failure.UNSUPPORTED_REQUEST
        },
    ): StepLog = StepLog(
        failure = failure,
        command = command,
        step = stepIndex,
        path = path,
        action = "none",
        tool = "",
        args = emptyMap(),
        ttftMs = 0,
        totalMs = 0,
        executed = false,
        pass = false,
        detail = detail,
        prompt = prompt,
        raw = raw,
    )

    private fun changed(before: List<UiNode>, after: List<UiNode>): Boolean =
        signature(before) != signature(after)

    private fun satisfied(step: StepLog, nodes: List<UiNode>): Boolean {
        if (step.tool != "type") return false
        val text = step.args["text"].orEmpty()
        if (text.isEmpty()) return false
        return nodes.any { it.editable && it.text.contains(text) }
    }

    private fun signature(nodes: List<UiNode>): String = nodes.joinToString("\n") {
        "${it.role}|${it.label}|${it.selected}|${it.focused}|${it.text}"
    }

    private fun titleFor(path: String): String = when (path) {
        Paths.FAST -> "Fast path"
        Paths.VLM -> "Vision fallback"
        else -> "Andy"
    }

    private fun fastTrace(snap: ScreenSnap): String =
        "(not sent to Andy)\n" + UiTreeCompactor.observe(snap.nodes)

    private data class Trace(val prompt: String = "", val raw: String = "", val parsed: String = "")
}
