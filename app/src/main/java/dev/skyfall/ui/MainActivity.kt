package dev.skyfall.ui

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import dev.skyfall.SkyfallApp

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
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
