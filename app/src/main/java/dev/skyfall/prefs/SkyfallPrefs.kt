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

    /**
     * What to call the model file in the logs and the model benchmark. Blank means
     * the default Gemma file. Set when another .litertlm file is imported.
     */
    var modelLabel: String
        get() = prefs.getString(KEY_MODEL_LABEL, "").orEmpty()
        set(value) {
            prefs.edit().putString(KEY_MODEL_LABEL, value.trim()).apply()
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
        const val UNSET = Int.MIN_VALUE

        private const val KEY_GPU = "use_gpu"
        private const val KEY_VLM = "vlm_key"
        private const val KEY_PROVIDER = "vlm_provider"
        private const val KEY_MODEL = "vlm_model"
        private const val KEY_BASE = "vlm_base"
        private const val KEY_DOWNLOAD = "model_download_id"
        private const val KEY_PILL_X = "pill_x"
        private const val KEY_PILL_Y = "pill_y"
        private const val KEY_ONBOARDING = "onboarding_done"
        private const val KEY_MODEL_LABEL = "model_label"
    }
}
