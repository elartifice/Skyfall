package dev.skyfall.ui

import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [33], qualifiers = "w390dp-h844dp-xxhdpi")
class UiShots {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    @Test fun emptyLight() = shot("ui-chat-empty-light.png") { GalleryChat(dark = false) }

    @Test fun emptyDark() = shot("ui-chat-empty-dark.png") { GalleryChat(dark = true) }

    @Test fun conversationLight() = shot("ui-chat-conversation-light.png") {
        GalleryChat(dark = false, runs = sampleConversation())
    }

    @Test fun conversationDark() = shot("ui-chat-conversation-dark.png") {
        GalleryChat(dark = true, runs = sampleConversation())
    }

    @Test fun listeningLight() = shot("ui-chat-listening-light.png", settleMs = 400) {
        GalleryChat(dark = false, draft = "Set an alarm for 7:30", live = "Set an alarm for 7:30", listening = true, level = 0.72f)
    }

    @Test fun listeningDark() = shot("ui-chat-listening-dark.png", settleMs = 400) {
        GalleryChat(dark = true, draft = "Set an alarm for 7:30", live = "Set an alarm for 7:30", listening = true, level = 0.72f)
    }

    @Test fun settingsLight() = shot("ui-settings-light.png") { GallerySettings(false) }

    @Test fun settingsDark() = shot("ui-settings-dark.png") { GallerySettings(true) }

    @Test fun onboardingLight() = shot("ui-onboarding-light.png") { GalleryOnboarding(false) }

    @Test fun onboardingDark() = shot("ui-onboarding-dark.png") { GalleryOnboarding(true) }

    @Test fun updateBanner() = shot("ui-update-banner-light.png") {
        GalleryChat(dark = false, banner = UpdateBannerUi("Update available", "Update to v0.1.8", "Update"))
    }

    private fun shot(name: String, settleMs: Long = 0, content: @androidx.compose.runtime.Composable () -> Unit) {
        rule.setContent(content)
        if (settleMs > 0) rule.mainClock.advanceTimeBy(settleMs)
        rule.waitForIdle()
        ShadowLooper.idleMainLooper()
        val view = rule.activity.window.decorView
        val bitmap = Bitmap.createBitmap(view.width.coerceAtLeast(1), view.height.coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        val latch = CountDownLatch(1)
        var copyResult = -1
        PixelCopy.request(rule.activity.window, bitmap, { result ->
            copyResult = result
            latch.countDown()
        }, Handler(Looper.getMainLooper()))
        ShadowLooper.idleMainLooper()
        check(latch.await(2, TimeUnit.SECONDS)) { "PixelCopy did not finish" }
        check(copyResult == PixelCopy.SUCCESS) { "PixelCopy failed: $copyResult" }
        val dir = File("/opt/cursor/artifacts")
        dir.mkdirs()
        File(dir, name).outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
