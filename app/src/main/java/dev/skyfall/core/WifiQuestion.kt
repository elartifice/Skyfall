package dev.skyfall.core

/** Read the default route without querying location-sensitive Wi-Fi identifiers. */
object WifiQuestion {
    data class Connection(
        val wifi: Boolean = false,
        val cellular: Boolean = false,
        val ethernet: Boolean = false,
        val vpn: Boolean = false,
        val validated: Boolean = false,
        val captivePortal: Boolean = false,
    )

    private val request = Regex(
        """(?:(?:can|could) you (?:please )?tell me |please )?""" +
            """(?:(?:which|what) wifi(?: network)? (?:am i|are we|i am|i'm|we are) (?:currently )?(?:on|connected to|using)|""" +
            """what(?:'s| is) (?:my|our|the) (?:current )?wifi (?:network(?: name)?|name|status)|""" +
            """(?:am i|are we) (?:on|connected to) wifi|is (?:my )?wifi connected|""" +
            """a qu[eé] (?:red )?wifi estoy conectad[oa]|estoy en wifi|estoy conectad[oa] (?:a|al) wifi)(?: please)?""",
    )
    private val wireless = Regex("""wi[\p{Pd}\s\p{Z}]*fi""")
    private val spaces = Regex("""[\s\p{Z}]+""")

    fun matches(clause: String): Boolean {
        val words = clause.lowercase().trim().trimStart('¿').trimEnd('?', '.', '!').replace('’', '\'')
        return request.matches(words.replace(wireless, "wifi").replace(spaces, " "))
    }

    private fun UiNode.wifiHeading() = !editable && wireless.matches(label.lowercase().trim())

    fun isWifiSettings(nodes: List<UiNode>): Boolean {
        if (nodes.firstOrNull()?.packageName != "com.android.settings") return false
        val heading = nodes.firstOrNull { it.wifiHeading() } ?: return false
        return nodes.all { it.packageName == "com.android.settings" && it.windowId == heading.windowId }
    }

    // Pixel Settings builds a row description from the title, summary and signal strength.
    // Check it independently of the merged child text. A nearby label or an SSID ending in
    // “· Connected” alone is not evidence that the network is connected.
    private fun connectedName(nodes: List<UiNode>): String? {
        val node = nodes.dropWhile { !it.wifiHeading() }.singleOrNull {
            it.clickable && !it.editable && it.role in setOf("item", "button") &&
                it.text.substringAfterLast(" · ", "").lowercase() in setOf("connected", "conectada", "conectado")
        } ?: return null
        val fields = node.text.split(" · ")
        if (fields.size != 2) return null
        val name = fields[0].trim()
        if (name.isEmpty() || name.toByteArray().size > 32 || name.equals("<unknown ssid>", true) ||
            name.any { it.isISOControl() || it.category == CharCategory.FORMAT }
        ) return null
        val prefix = "$name,${fields[1]}"
        return name.takeIf { node.contentDescription == prefix || node.contentDescription.startsWith("$prefix,") }
    }

    fun answer(nodes: List<UiNode>, connection: Connection?): String {
        val settings = isWifiSettings(nodes)
        val toggle = if (settings) nodes.singleOrNull { it.role == "switch" && it.wifiHeading() } else null
        val name = if (settings && toggle?.checked != false) connectedName(nodes) else null
        val wifi = connection?.wifi == true
        val route = when {
            connection == null -> "I can't verify an active data connection."
            connection.vpn && wifi && connection.cellular -> "Your VPN reports both Wi-Fi and mobile data."
            connection.vpn && wifi -> "Your VPN reports a Wi-Fi connection."
            connection.vpn -> "A VPN is active. I can't verify its Wi-Fi connection."
            wifi && connection.cellular -> "Android reports both Wi-Fi and mobile data."
            wifi && name != null -> "You're connected to Wi-Fi “$name”."
            wifi -> "You're connected to Wi-Fi."
            connection.cellular -> "Mobile data is the default connection."
            connection.ethernet -> "Ethernet is the default connection."
            else -> "I can't verify the active connection."
        }
        val detail = when {
            name != null && (!wifi || connection.vpn || connection.cellular) ->
                "Android lists “$name” as connected in Wi-Fi settings."
            !wifi && toggle?.checked == false -> "Wi-Fi is switched off in Settings."
            name == null -> "I can't see the Wi-Fi network name. Check Wi-Fi settings."
            else -> ""
        }
        val internet = when {
            connection?.captivePortal == true -> "This connection may need sign-in."
            connection?.validated == true -> "Android verified internet access."
            wifi -> "Android hasn't confirmed internet access."
            else -> ""
        }
        return listOf(route, detail, internet).filter { it.isNotEmpty() }.joinToString(" ")
    }
}
