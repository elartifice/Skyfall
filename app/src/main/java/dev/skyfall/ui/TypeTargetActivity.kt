package dev.skyfall.ui

import android.app.Activity
import android.os.Bundle
import android.view.WindowInsets
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import dev.skyfall.R

/** A real EditText used to check that a confirmed type actually lands. */
class TypeTargetActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val field = EditText(this).apply {
            id = R.id.type_target
            hint = "Message"
            contentDescription = "Message"
        }
        val result = TextView(this).apply {
            id = R.id.send_result
            text = ""
        }
        val send = Button(this).apply {
            id = R.id.send_target
            text = "Send"
            contentDescription = "Send"
            setOnClickListener { result.text = "sent" }
        }
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            // targetSdk 35 lays this activity behind the status bar and camera cutout.
            setOnApplyWindowInsetsListener { view, insets ->
                val safe = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                view.setPadding(safe.left, safe.top, safe.right, safe.bottom)
                insets
            }
            addView(field)
            addView(send)
            addView(result)
        }
        setContentView(column)
    }
}
