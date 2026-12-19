package dev.skyfall.ui

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.mutableStateOf
import dev.skyfall.SkyfallApp

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        applyCommand(intent)
        // Android 15 draws edge to edge. Transparent bars, content padded below.
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT),
        )
        setContent {
            SkyfallTheme {
                SkyfallScreen()
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        applyCommand(intent)
    }

    override fun onResume() {
        super.onResume()
        SkyfallApp.from(this).runtime.onActivityResume(this)
    }

    override fun onPause() {
        SkyfallApp.from(this).runtime.onActivityPause()
        super.onPause()
    }

    private fun applyCommand(intent: Intent) {
        val text = intent.getStringExtra(EXTRA_COMMAND)?.trim().orEmpty()
        if (text.isNotEmpty()) pendingCommand.value = text
    }

    companion object {
        const val EXTRA_COMMAND = "command"

        /** Filled by an adb `am start --es command ...` so a command can be entered without the soft keyboard. */
        val pendingCommand = mutableStateOf("")
    }
}
