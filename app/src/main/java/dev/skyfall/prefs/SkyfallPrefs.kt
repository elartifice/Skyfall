package dev.skyfall.prefs

import android.content.Context
import dev.skyfall.core.GeminiModel

class SkyfallPrefs(context: Context) {
    private val prefs = context.getSharedPreferences("skyfall", Context.MODE_PRIVATE)

    var allowSystemSpeech: Boolean
        get() = prefs.getBoolean("allow_system_speech", false)
        set(value) { prefs.edit().putBoolean("allow_system_speech", value).apply() }

    val vlmApiKey: String
        get() = prefs.getString(KEY_VLM, "").orEmpty()

    val vlmProvider: String
        get() = prefs.getString(KEY_PROVIDER, PROVIDER_GEMINI).orEmpty().ifBlank { PROVIDER_GEMINI }

    val vlmModel: String
        get() = prefs.getString(KEY_MODEL, "").orEmpty()

    val vlmBaseUrl: String
        get() = prefs.getString(KEY_BASE, DEFAULT_OPENAI_BASE).orEmpty().ifBlank { DEFAULT_OPENAI_BASE }

    val navigationAdvice: Boolean
        get() = prefs.getBoolean(KEY_ADVICE, false)

    /** Change destination and credentials together. A key saved for one provider never follows a switch. */
    fun saveVision(provider: String, apiKey: String, model: String, baseUrl: String, advice: Boolean) {
        val base = baseUrl.trim().ifBlank { DEFAULT_OPENAI_BASE }
        val changed = provider != vlmProvider || provider == PROVIDER_OPENAI && base.trimEnd('/') != vlmBaseUrl.trimEnd('/')
        val key = if (changed) "" else apiKey.trim()
        prefs.edit()
            .putString(KEY_PROVIDER, provider)
            .putString(KEY_VLM, key)
            .putString(KEY_MODEL, model.trim())
            .putString(KEY_BASE, base)
            .putBoolean(KEY_ADVICE, key.isNotEmpty() && advice)
            .apply()
    }

    /** Left edge of the status pill, or [UNSET] until the tester drags it. */
    var pillX: Int
        get() = prefs.getInt(KEY_PILL_X, UNSET)
        set(value) {
            prefs.edit().putInt(KEY_PILL_X, value).apply()
        }

    var pillY: Int
        get() = prefs.getInt(KEY_PILL_Y, UNSET)
        set(value) {
            prefs.edit().putInt(KEY_PILL_Y, value).apply()
        }

    /** First-run guide. Skip and finish both set this, then the chat screen stays. */
    var onboardingDone: Boolean
        get() = prefs.getBoolean(KEY_ONBOARDING, false)
        set(value) {
            prefs.edit().putBoolean(KEY_ONBOARDING, value).apply()
        }

    /** System download id, or -1. Committed so a process death can still finish the move. */
    var modelDownloadId: Long
        get() = prefs.getLong(KEY_DOWNLOAD, -1L)
        set(value) {
            prefs.edit().putLong(KEY_DOWNLOAD, value).commit()
        }

    fun resolvedModel(): String = vlmModel.ifBlank {
        if (vlmProvider == PROVIDER_OPENAI) DEFAULT_OPENAI_MODEL else DEFAULT_GEMINI_MODEL
    }

    companion object {
        const val PROVIDER_GEMINI = "gemini"
        const val PROVIDER_OPENAI = "openai"
        val DEFAULT_GEMINI_MODEL = GeminiModel.default.id
        const val DEFAULT_OPENAI_MODEL = "gpt-4o-mini"
        const val DEFAULT_OPENAI_BASE = "https://api.openai.com"
        const val UNSET = Int.MIN_VALUE

        private const val KEY_VLM = "vlm_key"
        private const val KEY_PROVIDER = "vlm_provider"
        private const val KEY_MODEL = "vlm_model"
        private const val KEY_BASE = "vlm_base"
        private const val KEY_ADVICE = "vlm_navigation_advice"
        private const val KEY_DOWNLOAD = "model_download_id"
        private const val KEY_PILL_X = "pill_x"
        private const val KEY_PILL_Y = "pill_y"
        private const val KEY_ONBOARDING = "onboarding_done"
    }
}
