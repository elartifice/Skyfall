package dev.skyfall

import android.app.Application
import android.content.res.Configuration
import android.graphics.Color
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import dev.skyfall.access.RouteBadge
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class OverlayRouteTest {
    @Test
    fun localizedBadgeWrapsWithoutDisplacingControlsAndClearsUnknownRoutes() {
        val app = RuntimeEnvironment.getApplication()
        val context = app.createConfigurationContext(Configuration(app.resources.configuration).apply {
            setLocale(Locale("es", "ES"))
            fontScale = 2f
        })
        val pill = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        val header = LinearLayout(context)
        val cancel = TextView(context).apply { setText(R.string.pill_cancel) }
        header.addView(TextView(context).apply { text = context.getString(R.string.pill_runs_in, 5) })
        header.addView(cancel)
        pill.addView(header)
        val badge = RouteBadge(pill, header, Color.parseColor("#FBF7F1"))
        for ((route, label) in mapOf("fast" to "Rápido", "local" to "Local", "gemini" to "Gemini", "cloud" to "Nube")) {
            val spoken = badge.show(route, 2048)
            assertEquals(label, badge.view.text.toString())
            assertTrue(!spoken.isNullOrBlank())
            assertEquals(spoken, badge.view.contentDescription)
            assertSame(header, badge.view.parent)
            // Leave room for just the existing controls.
            header.measure(0, 0)
            val controlsOnly = header.measuredWidth - badge.view.measuredWidth
            badge.show(route, controlsOnly)
            assertSame(pill, badge.view.parent)
            assertSame(cancel, header.getChildAt(1))
            assertEquals(View.VISIBLE, cancel.visibility)
        }
        for (unknown in listOf(null, "unrecognized")) {
            badge.show("gemini", 2048)
            assertNull(badge.show(unknown, 2048))
            assertEquals(View.GONE, badge.view.visibility)
            assertNull(badge.view.contentDescription)
            assertTrue(badge.view.text.isEmpty())
        }
    }
}
