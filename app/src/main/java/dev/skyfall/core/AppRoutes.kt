package dev.skyfall.core

/**
 * Only the next action is resolved. IDs expire on every observation.
 * A missing target means wait (then stop), never try a different app or recipient.
 */
internal object AppRoutes {
    const val X = "com.twitter.android"
    const val WHATSAPP = "com.whatsapp"
    private val clockPackages = setOf("com.google.android.deskclock", "com.android.deskclock")
    private val clock = Regex("""(?i)(?:please )?(?:open|go to|show) (?:the )?(world clock|stopwatch|timers?|alarms?)(?: tab)?[.?!]?""")
    private val chat = Regex("""(?i)(?:please )?open (.+?)['’]s chat( in whatsapp)?[.?!]?""")
    private val post = Regex("""(?is)(?:please )?write (?:a )?post on (?:x|twitter)(?: saying (.+)|[.?!])?""")

    class Route(
        val steps: List<(List<UiNode>) -> AgentAction?>,
        val arrived: ((List<UiNode>) -> Boolean)? = null,
    )

    fun ready(clause: String, screen: List<UiNode>): Boolean {
        if (screen.isEmpty()) return false
        val route = plan(clause, screen)
        if (route != null) return route.steps.isEmpty() || route.steps.first()(screen) != null
        return FastPath.match(clause, screen) != null || FastPath.isQuestion(clause)
    }

    fun plan(clause: String, nodes: List<UiNode>): Route? {
        val pkg = nodes.firstOrNull()?.packageName
        clock.matchEntire(clause)?.let { match ->
            if (pkg !in clockPackages) return null
            val tab = match.groupValues[1].lowercase().removeSuffix("s")
            val labels = when (tab) {
                "world clock" -> setOf("world clock", "clock", "reloj", "reloj mundial")
                "stopwatch" -> setOf(tab, "cronómetro")
                "alarm" -> setOf(tab, "alarms", "alarma", "alarmas")
                else -> setOf(tab, "timers", "temporizador", "temporizadores")
            }
            fun target(screen: List<UiNode>) = screen.singleOrNull { node ->
                node.packageName == pkg && node.clickable &&
                    listOf(node.text, node.contentDescription, node.primaryLabel).any {
                        FastPath.norm(it).substringBefore(" tab").removeSuffix(" pestaña") in labels
                    }
            }
            return Route(
                steps = listOf({ screen -> target(screen)?.let { AgentAction.Tap(it.id) } }),
                arrived = if (nodes.any { it.selected }) ({ screen -> target(screen)?.selected == true }) else null,
            )
        }
        chat.matchEntire(clause)?.let { match ->
            val name = match.groupValues[1].trim()
            val launch = match.groupValues[2].isNotEmpty() && pkg != WHATSAPP
            return Route(
                steps = buildList {
                    if (launch) add { AgentAction.OpenApp("WhatsApp") }
                    add { screen ->
                        screen.singleOrNull { node ->
                            node.packageName == WHATSAPP && node.clickable && !node.editable &&
                                node.primaryLabel.ifBlank { node.label }.equals(name, ignoreCase = true)
                        }?.let { AgentAction.Tap(it.id) }
                    }
                },
                arrived = { screen ->
                    // A chat list can have a search field. A message can mention another contact.
                    val titles = screen.filter { it.viewId == "conversation_contact_name" }
                    val header = if (titles.isEmpty()) {
                        screen.firstOrNull()?.takeIf {
                            it.viewId.isEmpty() && !it.clickable && !it.editable && !it.scrollable
                        }
                    } else titles.singleOrNull()
                    header?.packageName == WHATSAPP && header.text.ifBlank { header.label }.equals(name, true) &&
                        screen.count(::messageField) == 1
                },
            )
        }
        post.matchEntire(clause)?.let { match ->
            val body = match.groupValues[1]
            return Route(
                steps = buildList {
                    if (pkg != X) add { AgentAction.OpenApp("X") }
                    if (composer(nodes) == null) add { screen ->
                        screen.singleOrNull(::opensComposer)?.let { AgentAction.Tap(it.id) }
                    }
                    if (body.isNotBlank()) add { screen ->
                        composer(screen)?.let { AgentAction.Type(it.id, body) }
                    }
                },
                arrived = if (body.isBlank()) ({ screen -> composer(screen) != null }) else null,
            )
        }
        return null
    }

    fun opensComposer(node: UiNode): Boolean =
        node.packageName == X && node.clickable && !node.editable &&
            (FastPath.norm(node.label) in setOf("compose", "compose post", "new post", "new tweet", "crear post") ||
                node.viewId == "tweet_fab" && FastPath.norm(node.label) in setOf("", "post", "tweet"))

    fun messageField(node: UiNode): Boolean =
        node.packageName == WHATSAPP && node.editable &&
            (node.viewId == "entry" || FastPath.norm(node.label) in setOf("message", "type a message", "mensaje"))

    private fun composer(nodes: List<UiNode>): UiNode? =
        nodes.singleOrNull { node ->
            node.packageName == X && node.editable &&
                (node.viewId in setOf("tweet_text", "tweet_text_view", "compose_text") ||
                    FastPath.norm(node.label) in setOf("what s happening", "what is happening", "qué está pasando", "post text"))
        }
}
