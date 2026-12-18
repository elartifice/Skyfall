package dev.skyfall.core

/**
 * Cheap opens that are not launcher apps. The action strings are the public
 * [android.provider.Settings] values, inlined so unit tests do not need the SDK.
 */
object SettingsIntents {
    const val BLUETOOTH = "android.settings.BLUETOOTH_SETTINGS"
    const val WIFI = "android.settings.WIFI_SETTINGS"
    const val NETWORK = "android.settings.WIRELESS_SETTINGS"
    const val DISPLAY = "android.settings.DISPLAY_SETTINGS"
    const val SOUND = "android.settings.SOUND_SETTINGS"
    const val BATTERY = "android.intent.action.POWER_USAGE_SUMMARY"
    const val LOCATION = "android.settings.LOCATION_SOURCE_SETTINGS"

    fun resolve(phrase: String): String? {
        var value = phrase.lowercase()
            .replace("&", " and ")
            .replace(Regex("[^a-z0-9]+"), " ")
            .trim()
            .replace(Regex(" +"), " ")
            .removePrefix("the ")
        listOf(" app", " page", " screen").forEach { suffix ->
            value = value.removeSuffix(suffix).trim()
        }
        value = value.removeSuffix(" settings").removeSuffix(" setting").trim()
        return when (value) {
            "bluetooth", "bt" -> BLUETOOTH
            "wifi", "wi fi" -> WIFI
            "network", "network and internet" -> NETWORK
            "display" -> DISPLAY
            "sound" -> SOUND
            "battery" -> BATTERY
            "location" -> LOCATION
            else -> null
        }
    }
}
