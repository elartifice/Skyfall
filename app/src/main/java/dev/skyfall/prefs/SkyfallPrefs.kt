package dev.skyfall.prefs

import android.content.Context
import dev.skyfall.core.RoutingConfig

class SkyfallPrefs(context: Context) {
    private val prefs = context.getSharedPreferences("skyfall", Context.MODE_PRIVATE)

    var useGpu: Boolean
        get() = prefs.getBoolean(KEY_GPU, RoutingConfig.DEFAULT_USE_GPU)
        set(value) {
            prefs.edit().putBoolean(KEY_GPU, value).apply()
        }

    var vlmApiKey: String
        get() = prefs.getString(KEY_VLM, "").orEmpty()
        set(value) {
            prefs.edit().putString(KEY_VLM, value.trim()).apply()
        }

    var vlmProvider: String
        get() = prefs.getString(KEY_PROVIDER, PROVIDER_GEMINI).orEmpty().ifBlank { PROVIDER_GEMINI }
        set(value) {
            prefs.edit().putString(KEY_PROVIDER, value).apply()
        }

    var vlmModel: String
        get() = prefs.getString(KEY_MODEL, "").orEmpty()
        set(value) {
            prefs.edit().putString(KEY_MODEL, value.trim()).apply()
        }

    var vlmBaseUrl: String
        get() = prefs.getString(KEY_BASE, DEFAULT_OPENAI_BASE).orEmpty().ifBlank { DEFAULT_OPENAI_BASE }
        set(value) {
            prefs.edit().putString(KEY_BASE, value.trim()).apply()
        }

    var continuousVoice: Boolean
        get() = prefs.getBoolean(KEY_CONTINUOUS, false)
        set(value) {
            prefs.edit().putBoolean(KEY_CONTINUOUS, value).apply()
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
        const val DEFAULT_GEMINI_MODEL = "gemini-2.5-flash"
        const val DEFAULT_OPENAI_MODEL = "gpt-4o-mini"
        const val DEFAULT_OPENAI_BASE = "https://api.openai.com"

        private const val KEY_GPU = "use_gpu"
        private const val KEY_VLM = "vlm_key"
        private const val KEY_PROVIDER = "vlm_provider"
        private const val KEY_MODEL = "vlm_model"
        private const val KEY_BASE = "vlm_base"
        private const val KEY_DOWNLOAD = "model_download_id"
        private const val KEY_CONTINUOUS = "continuous_voice"
    }
}
