package dev.skyfall

import dev.skyfall.core.RawNode
import dev.skyfall.core.UiNode
import dev.skyfall.core.UiTreeCompactor
import dev.skyfall.core.WifiQuestion
import dev.skyfall.core.WifiQuestion.Connection
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WifiQuestionTest {
    private val connected = Connection(wifi = true, validated = true)
    private val heading = UiNode(
        1, "Switch", "Wi-Fi", "", true, false, false, "com.android.settings",
        role = "switch", checked = true, windowId = 3,
    )
    private val row = heading.copy(
        id = 2, className = "LinearLayout", role = "item", text = "Cafe · Connected",
        contentDescription = "Cafe,Connected,Wi-Fi signal full,Secured", checked = false,
    )

    @Test fun recognizesOnlyReadOnlyWifiQuestions() {
        for (text in listOf(
            "Which Wi-Fi network am I connected to?", "What Wi‑Fi am I on?", "Am I on wifi?",
            "What’s my Wi Fi network name?", "Could you tell me which wifi I'm currently using?",
            "¿A qué red wifi estoy conectada?",
        )) assertTrue(text, WifiQuestion.matches(text))
        for (text in listOf(
            "Open Wi-Fi settings", "connect to Wi-Fi", "turn wifi off", "Is my Wi-Fi enabled?",
            "Type what Wi-Fi am I on", "Which wifi am I on and send it to Ada?",
            "What's my Wi-Fi password?", "Which network am I connected to?",
        )) assertFalse(text, WifiQuestion.matches(text))
    }

    @Test fun statusDoesNotInventANameOrClaimUnverifiedInternetAccess() {
        val answer = WifiQuestion.answer(emptyList(), connected)
        assertTrue(answer.contains("connected to Wi-Fi"))
        assertTrue(answer.contains("can't see the Wi-Fi network name"))
        assertTrue(answer.contains("verified internet access"))
        val captive = WifiQuestion.answer(emptyList(), Connection(wifi = true, captivePortal = true))
        assertTrue(captive.contains("sign-in"))
        assertFalse(captive.contains("verified internet access"))
        val limited = WifiQuestion.answer(emptyList(), Connection(wifi = true))
        assertTrue(limited.contains("hasn't confirmed internet access"))
    }

    @Test fun mobileVpnAndUnavailableRoutesDoNotProveWifiIsOff() {
        val vpn = WifiQuestion.answer(emptyList(), Connection(vpn = true))
        assertTrue(vpn.contains("VPN") && vpn.contains("can't verify"))
        val both = WifiQuestion.answer(emptyList(), Connection(vpn = true, cellular = true, wifi = true))
        assertTrue(both.contains("VPN") && both.contains("Wi-Fi and mobile data"))
        for (route in listOf(Connection(cellular = true), Connection(ethernet = true), Connection(), null)) {
            val answer = WifiQuestion.answer(emptyList(), route)
            assertFalse(answer.contains("switched off") || answer.contains("connected to Wi-Fi"))
            assertTrue(answer.contains("can't see"))
        }
        val off = WifiQuestion.answer(listOf(heading.copy(checked = false), row), Connection(cellular = true))
        assertTrue(off.contains("switched off") && off.contains("Mobile data"))
        assertFalse(off.contains("Cafe"))
    }

    @Test fun sameSettingsRowSuppliesNameWithoutInferringDefaultTransport() {
        val nodes = listOf(heading, row)
        assertTrue(WifiQuestion.isWifiSettings(nodes))
        val wifi = WifiQuestion.answer(nodes, connected)
        assertTrue(wifi.contains("connected to Wi-Fi “Cafe”"))
        val mobile = WifiQuestion.answer(nodes, Connection(cellular = true))
        assertTrue(mobile.contains("Mobile data") && mobile.contains("“Cafe” as connected"))
        assertTrue(WifiQuestion.answer(nodes, null).contains("“Cafe” as connected"))
    }

    @Test fun neverGuessFromNearbySavedLookalikeOrAmbiguousRows() {
        for (nodes in listOf(
            listOf(row), listOf(row, heading),
            listOf(heading, row.copy(packageName = "another.app")),
            listOf(heading, row.copy(windowId = 4)),
            listOf(heading, row.copy(text = "Cafe · Saved")),
            listOf(heading, row.copy(text = "Cafe"), row.copy(id = 3, text = "Connected")),
            listOf(heading, row.copy(contentDescription = "Cafe · Connected,Secured")),
            listOf(heading, row.copy(contentDescription = "Other,Connected")),
            listOf(heading, row, row.copy(id = 3, text = "Other · Connected")),
            listOf(heading, row.copy(editable = true)),
        )) assertFalse(WifiQuestion.answer(nodes, connected).contains("Cafe"))
    }

    @Test fun compactedSettingsPreferencePreservesIndependentTitleAndSummaryEvidence() {
        fun label(id: Int, text: String) = RawNode(
            id, "TextView", text, "", false, false, false, packageName = "com.android.settings", windowId = 3,
        )
        val preference = label(2, "").copy(
            className = "LinearLayout", clickable = true, contentDescription = "Cafe,Connected,Signal full",
            children = listOf(label(3, "Cafe"), label(4, "Connected")),
        )
        val tree = label(0, "").copy(className = "RecyclerView", children = listOf(label(1, "Wi-Fi"), preference))
        val answer = WifiQuestion.answer(UiTreeCompactor.compact(tree), connected)
        assertTrue(answer.contains("“Cafe”"))
    }
}
