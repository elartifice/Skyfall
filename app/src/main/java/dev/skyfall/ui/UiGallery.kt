package dev.skyfall.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import dev.skyfall.core.CommandRun
import dev.skyfall.core.Paths
import dev.skyfall.core.StepLog
import dev.skyfall.model.ModelStatus
import dev.skyfall.model.ModelTransfer
import dev.skyfall.prefs.SkyfallPrefs

internal fun sampleConversation(): List<CommandRun> = listOf(
    CommandRun(
        id = "adhoc",
        utterance = "What's on my screen?",
        steps = listOf(
            step(
                tool = "answer",
                args = mapOf("text" to "Clock is open on the Alarm tab."),
                detail = "Clock is open on the Alarm tab.",
                path = Paths.GEMMA,
                totalMs = 640,
            ),
        ),
        pass = null,
        atEpochMs = 2,
    ),
    CommandRun(
        id = "adhoc",
        utterance = "Open Clock and tap Alarm",
        steps = listOf(
            step(tool = "openApp", args = mapOf("name" to "Clock"), detail = "Clock", path = Paths.FAST, totalMs = 180),
            step(tool = "tap", args = mapOf("nodeId" to "4"), detail = "Alarm", path = Paths.FAST, totalMs = 220),
        ),
        pass = null,
        atEpochMs = 1,
    ),
)

private fun step(
    tool: String,
    args: Map<String, String>,
    detail: String,
    path: String,
    totalMs: Long,
) = StepLog(
    command = "",
    step = 1,
    path = path,
    action = tool,
    tool = tool,
    args = args,
    ttftMs = 40,
    totalMs = totalMs,
    executed = true,
    pass = true,
    detail = detail,
)

internal fun sampleStatus(phase: ModelStatus.Phase = ModelStatus.Phase.READY) = ModelStatus(
    phase = phase,
    backendLabel = "CPU",
    detail = if (phase == ModelStatus.Phase.READY) "Ready" else "Model file not loaded",
    modelPath = "/sdcard/Android/data/dev.skyfall/files/models/gemma-4-E2B-it.litertlm",
)

internal fun sampleVision() = VisionDraft(
    provider = SkyfallPrefs.PROVIDER_GEMINI,
    apiKey = "",
    model = "",
    baseUrl = SkyfallPrefs.DEFAULT_OPENAI_BASE,
)

internal fun sampleUpdate() = UpdateDraft(
    installed = "Installed v0.1.7 (7)",
    headline = "",
    detail = "",
    error = false,
    action = null,
    working = false,
)

@Composable
internal fun GalleryChat(
    dark: Boolean,
    runs: List<CommandRun> = emptyList(),
    draft: String = "",
    live: String? = null,
    listening: Boolean = false,
    level: Float = 0f,
    banner: UpdateBannerUi? = null,
) {
    SkyfallTheme(darkTheme = dark) {
        Box(Modifier.fillMaxSize()) {
            ChatScreen(
                chip = "On-device · Ready",
                chipReady = true,
                runs = runs,
                draft = draft,
                liveText = live,
                listening = listening,
                level = level,
                busy = false,
                banner = banner,
                onDraft = {},
                onMic = {},
                onSend = {},
                onSuggest = {},
                onSettings = {},
                onUpdate = {},
                pulse = false,
            )
        }
    }
}

@Preview(name = "Chat empty", widthDp = 390, heightDp = 844, showBackground = true)
@Composable
private fun PreviewChatEmpty() = GalleryChat(dark = false)

@Preview(name = "Chat empty dark", widthDp = 390, heightDp = 844, showBackground = true)
@Composable
private fun PreviewChatEmptyDark() = GalleryChat(dark = true)

@Preview(name = "Conversation", widthDp = 390, heightDp = 844, showBackground = true)
@Composable
private fun PreviewConversation() = GalleryChat(dark = false, runs = sampleConversation())

@Preview(name = "Conversation dark", widthDp = 390, heightDp = 844, showBackground = true)
@Composable
private fun PreviewConversationDark() = GalleryChat(dark = true, runs = sampleConversation())

@Preview(name = "Listening", widthDp = 390, heightDp = 844, showBackground = true)
@Composable
private fun PreviewListening() = GalleryChat(
    dark = false,
    draft = "Set an alarm for 7:30",
    live = "Set an alarm for 7:30",
    listening = true,
    level = 0.72f,
)

@Preview(name = "Listening dark", widthDp = 390, heightDp = 844, showBackground = true)
@Composable
private fun PreviewListeningDark() = GalleryChat(
    dark = true,
    draft = "Set an alarm for 7:30",
    live = "Set an alarm for 7:30",
    listening = true,
    level = 0.72f,
)

@Preview(name = "Update banner", widthDp = 390, heightDp = 844, showBackground = true)
@Composable
private fun PreviewBanner() = GalleryChat(
    dark = false,
    banner = UpdateBannerUi("Update available", "Update to v0.1.8", "Update"),
)

@Composable
internal fun GallerySettings(dark: Boolean) {
    SkyfallTheme(darkTheme = dark) {
        SettingsScreen(
            accessOn = true,
            status = sampleStatus(),
            transfer = ModelTransfer(),
            useGpu = false,
            vision = sampleVision(),
            update = sampleUpdate(),
            busy = false,
            runs = emptyList(),
            selfTest = emptyList(),
            note = "",
            onBack = {},
            onAccess = {},
            onGpu = {},
            onDownload = {},
            onImport = {},
            onVision = {},
            onCheckUpdate = {},
            onStartUpdate = {},
            onRun = {},
            onRunAll = {},
            onSelfTest = {},
            onExport = {},
        )
    }
}

@Preview(name = "Settings", widthDp = 390, heightDp = 844, showBackground = true)
@Composable
private fun PreviewSettings() = GallerySettings(false)

@Preview(name = "Settings dark", widthDp = 390, heightDp = 844, showBackground = true)
@Composable
private fun PreviewSettingsDark() = GallerySettings(true)

@Composable
internal fun GalleryOnboarding(dark: Boolean) {
    SkyfallTheme(darkTheme = dark) {
        OnboardingScreen(
            step = 0,
            accessOn = false,
            micOn = false,
            modelReady = false,
            transferMessage = "",
            transferRunning = false,
            onSkip = {},
            onEnableAccess = {},
            onAllowMic = {},
            onDownload = {},
            onBack = {},
            onContinue = {},
        )
    }
}

@Preview(name = "Onboarding", widthDp = 390, heightDp = 844, showBackground = true)
@Composable
private fun PreviewOnboarding() = GalleryOnboarding(false)

@Preview(name = "Onboarding dark", widthDp = 390, heightDp = 844, showBackground = true)
@Composable
private fun PreviewOnboardingDark() = GalleryOnboarding(true)
