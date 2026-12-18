package dev.skyfall.ui

import android.app.Activity
import android.os.Bundle
import dev.skyfall.SkyfallApp

/**
 * A blank window used only to start the microphone foreground service.
 * The accessibility button must not bring the Skyfall chat forward.
 */
class MicTrampolineActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        overridePendingTransition(0, 0)
    }

    override fun onResume() {
        super.onResume()
        SkyfallApp.from(this).runtime.onTrampolineResume(this)
    }

    override fun finish() {
        super.finish()
        overridePendingTransition(0, 0)
    }
}
