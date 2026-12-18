package dev.skyfall.voice

import android.app.Activity
import android.os.Bundle
import android.view.WindowManager
import dev.skyfall.SkyfallApp

/** A visible, transparent activity just for starting the microphone service from the shortcut. */
class MicArmActivity : Activity() {
    private val runtime get() = SkyfallApp.from(this).runtime

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE)
    }

    override fun onResume() {
        super.onResume()
        runtime.onActivityResume(this)
    }

    override fun onPause() {
        runtime.onActivityPause()
        super.onPause()
    }
}
