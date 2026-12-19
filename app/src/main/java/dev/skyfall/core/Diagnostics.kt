package dev.skyfall.core

/** Only closed values from this file may add fields to the shared diagnostics. */
enum class Failure {
    CANCELLED, MANUAL_SCREEN, UNSUPPORTED_REQUEST, ACTION_FAILED, NO_CONTROL, SCREEN_CHANGED,
    ANDY_NOT_READY, ANDY_TOO_MANY_CONTROLS, ANDY_INFERENCE, ANDY_LOW_CONFIDENCE, ANDY_HANDOFF, ANDY_WAIT,
    CALENDAR_NOT_READY, CALENDAR_TIME_UNSUPPORTED,
    CONTACT_REQUEST, CONTACTS_UNAVAILABLE, CONTACT_NOT_FOUND, CONTACT_AMBIGUOUS, CONTACT_CHANGED,
    WHATSAPP_NOT_READY, WHATSAPP_PROFILE_UNVERIFIED, WHATSAPP_SEARCH_UNAVAILABLE,
    WHATSAPP_RESULT_UNVERIFIED, WHATSAPP_THREAD_UNVERIFIED, WHATSAPP_DRAFT_UNAVAILABLE,
    SCREENSHOT_UNAVAILABLE, ACCESSIBILITY_OFF, NO_KEY, INVALID_CONFIG, KEY_REJECTED,
    APP_RESTRICTED, SERVICE_DISABLED, ACCESS_DENIED, MODEL_UNAVAILABLE, RATE_LIMIT,
    PROVIDER_UNAVAILABLE, REQUEST_REJECTED, TIMEOUT, NETWORK, INVALID_RESPONSE,
    RESPONSE_TOO_LARGE, OUTPUT_LIMIT, BLOCKED, EMPTY_ANSWER, UNVERIFIED_HINT, ECHO,
}

enum class VisionUse { SCREEN_QUESTION, NAVIGATION_HINT }

enum class GeminiModel(val id: String, val label: String) {
    FLASH_35_LITE("gemini-3.5-flash-lite", "Gemini 3.5 Flash-Lite"),
    FLASH_38("gemini-3.8-flash", "Gemini 3.8 Flash"),
    FLASH_36("gemini-3.6-flash", "Gemini 3.6 Flash"),
    FLASH_31_LITE("gemini-3.1-flash-lite", "Gemini 3.1 Flash-Lite");

    companion object {
        val default = FLASH_35_LITE
        fun known(raw: String) = entries.firstOrNull { it.id == raw.trim().removePrefix("models/") }
    }
}

data class VisionTrace(
    val gemini: Boolean,
    val model: GeminiModel? = null,
    val httpStatus: Int? = null,
)
