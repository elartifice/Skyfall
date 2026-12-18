package dev.skyfall.ui

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import dev.skyfall.SkyfallApp

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Android 15 draws every app behind the system bars. Opt in on older
        // versions too, so one set of inset padding is right everywhere.
        enableEdgeToEdge()
        setContent {
            SkyfallTheme {
                SkyfallScreen()
            }
        }
    }

    override fun onResume() {
        super.onResume()
        SkyfallApp.from(this).runtime.onActivityResume(this)
    }

    override fun onPause() {
        SkyfallApp.from(this).runtime.onActivityPause()
        super.onPause()
    }
}
