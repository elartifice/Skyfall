package dev.skyfall.ui

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.skyfall.R
import dev.skyfall.SkyfallApp
import dev.skyfall.model.ModelStatus
import dev.skyfall.update.UpdateMessages
import dev.skyfall.update.UpdateState

private const val PLACE_ONBOARDING = "onboarding"
private const val PLACE_CHAT = "chat"
private const val PLACE_SETTINGS = "settings"

@Composable
fun SkyfallScreen() {
    val context = LocalContext.current
    val runtime = SkyfallApp.from(context).runtime
    val updater = SkyfallApp.from(context).updater
    val lifecycleOwner = LocalLifecycleOwner.current
    var place by rememberSaveable {
        mutableStateOf(if (runtime.prefs.onboardingDone) PLACE_CHAT else PLACE_ONBOARDING)
    }
    var onboardStep by rememberSaveable { mutableIntStateOf(0) }
    var accessOn by remember { mutableStateOf(runtime.accessibilityEnabled()) }
    var micOn by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED,
        )
    }
    var command by rememberSaveable { mutableStateOf("") }
    val seeded by MainActivity.pendingCommand
    var dictateAfterGrant by remember { mutableStateOf(false) }
    var allowSystemSpeech by remember { mutableStateOf(runtime.prefs.allowSystemSpeech) }
    var seenMicPrompt by remember { mutableIntStateOf(0) }
    val status by runtime.modelStatus.collectAsState()
    val transfer by runtime.modelTransfer.collectAsState()
    val runs by runtime.runs.collectAsState()
    val report by runtime.reports.state.collectAsState()
    val createReport = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) runtime.reports.start(uri)
    }
    val busy by runtime.busy.collectAsState()
    val note by runtime.note.collectAsState()
    val listening by runtime.listening.collectAsState()
    val heard by runtime.heard.collectAsState()
    val level by runtime.voiceLevel.collectAsState()
    val micPrompt by runtime.micPrompt.collectAsState()
    val updateState by updater.state.collectAsState()

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            // A permission result after leaving the screen must not restart dictation.
            if (event == Lifecycle.Event.ON_STOP) dictateAfterGrant = false
            if (event == Lifecycle.Event.ON_RESUME) {
                accessOn = runtime.accessibilityEnabled()
                micOn = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(heard, listening) {
        if (listening || heard.isNotEmpty()) command = heard
    }
    LaunchedEffect(seeded) {
        if (seeded.isNotBlank()) command = seeded
    }
    LaunchedEffect(runs.firstOrNull()?.utterance, listening, busy) {
        val latest = runs.firstOrNull()?.utterance
        if (!listening && !busy && latest != null && command.isNotEmpty() && latest == command.trim()) {
            command = ""
        }
    }

    val micPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        micOn = granted
        val activity = context as? Activity
        val dictate = dictateAfterGrant
        dictateAfterGrant = false
        if (granted && dictate) {
            runtime.startDictation()
        } else {
            runtime.onMicResult(granted, activity)
        }
    }
    val importModel = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) runtime.importModel(uri)
    }

    LaunchedEffect(micPrompt) {
        if (micPrompt > seenMicPrompt) {
            seenMicPrompt = micPrompt
            micPermission.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    fun finishOnboarding() {
        runtime.prefs.onboardingDone = true
        place = PLACE_CHAT
    }

    val background = MaterialTheme.colorScheme.background
    androidx.compose.foundation.layout.Box(
        Modifier
            .fillMaxSize()
            .background(background)
            .windowInsetsPadding(WindowInsets.safeDrawing),
    ) {
        when (place) {
            PLACE_ONBOARDING -> OnboardingScreen(
                step = onboardStep,
                accessOn = accessOn,
                micOn = micOn,
                modelReady = status.phase == ModelStatus.Phase.READY,
                transferMessage = transfer.message,
                transferRunning = transfer.running,
                onSkip = { finishOnboarding() },
                onEnableAccess = { runtime.openAccessibilitySettings() },
                onAllowMic = { micPermission.launch(Manifest.permission.RECORD_AUDIO) },
                onDownload = { runtime.downloadModel() },
                onBack = { onboardStep = (onboardStep - 1).coerceAtLeast(0) },
                onContinue = {
                    if (onboardStep >= 2) finishOnboarding() else onboardStep += 1
                },
            )
            PLACE_SETTINGS -> SettingsScreen(
                accessOn = accessOn,
                allowSystemSpeech = allowSystemSpeech,
                onSystemSpeech = {
                    runtime.setSystemSpeechAllowed(it)
                    allowSystemSpeech = it
                },
                status = status,
                transfer = transfer,
                vision = VisionDraft(
                    provider = runtime.prefs.vlmProvider,
                    apiKey = runtime.prefs.vlmApiKey,
                    model = runtime.prefs.vlmModel,
                    baseUrl = runtime.prefs.vlmBaseUrl,
                    navigationAdvice = runtime.prefs.navigationAdvice,
                ),
                update = updateDraft(updateState, updater.installedLabel()),
                busy = busy,
                runs = runs,
                note = note,
                onBack = { place = PLACE_CHAT },
                onAccess = { runtime.openAccessibilitySettings() },
                onDownload = { runtime.downloadModel() },
                onImport = { importModel.launch(arrayOf("*/*")) },
                onVision = { draft ->
                    runtime.prefs.saveVision(draft.provider, draft.apiKey, draft.model, draft.baseUrl, draft.navigationAdvice)
                },
                onCheckUpdate = { updater.checkFromButton() },
                onStartUpdate = { updater.startUpdate() },
                onExport = { runtime.exportLog() },
                report = report,
                onStartReport = {
                    runtime.stopVoice()
                    createReport.launch("Skyfall-diagnostics.json")
                },
                onStopReport = { runtime.reports.stop() },
                onRetryReport = { runtime.reports.retry() },
            )
            else -> ChatScreen(
                chip = modelChip(status, busy),
                chipReady = status.phase == ModelStatus.Phase.READY && !busy,
                runs = runs,
                draft = command,
                liveText = liveTranscript(command, listening, busy, runs.firstOrNull()?.utterance),
                listening = listening,
                level = level,
                busy = busy,
                banner = bannerFor(updateState),
                onDraft = { command = it },
                onMic = {
                    if (listening) {
                        runtime.stopVoice()
                    } else if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                        runtime.startDictation()
                    } else {
                        dictateAfterGrant = true
                        micPermission.launch(Manifest.permission.RECORD_AUDIO)
                    }
                },
                onSend = { runtime.runUtterance(command) },
                onSuggest = { text ->
                    command = text
                    runtime.runUtterance(text)
                },
                onSettings = { place = PLACE_SETTINGS },
                onUpdate = { updater.startUpdate() },
            )
        }
    }
}

private fun liveTranscript(draft: String, listening: Boolean, busy: Boolean, latestUtterance: String?): String? {
    if (draft.isEmpty()) return null
    if (latestUtterance != null && latestUtterance == draft.trim()) return null
    return if (listening || busy) draft else null
}

@Composable
private fun modelChip(status: ModelStatus, busy: Boolean): String = stringResource(
    when {
        busy -> R.string.chip_working
        status.phase == ModelStatus.Phase.READY -> R.string.chip_ready
        status.phase == ModelStatus.Phase.WARMING -> R.string.chip_starting
        status.phase == ModelStatus.Phase.FAILED -> R.string.chip_unavailable
        else -> R.string.chip_setup
    },
)

@Composable
private fun bannerFor(state: UpdateState): UpdateBannerUi? = when (state) {
    is UpdateState.Available -> UpdateBannerUi(
        title = stringResource(R.string.update_available),
        detail = UpdateMessages.updateButton(state.release.versionName),
        action = stringResource(R.string.update_action),
    )
    is UpdateState.Downloading -> UpdateBannerUi(
        title = stringResource(R.string.update_available),
        detail = state.message,
        action = null,
    )
    is UpdateState.Installing -> UpdateBannerUi(
        title = stringResource(R.string.update_installing),
        detail = state.message,
        action = null,
    )
    is UpdateState.Notice -> if (state.error) {
        UpdateBannerUi(title = stringResource(R.string.update_available), detail = state.message, action = null)
    } else {
        null
    }
    else -> null
}

@Composable
private fun updateDraft(state: UpdateState, installed: String): UpdateDraft {
    val checking = stringResource(R.string.checking_updates)
    return when (state) {
        is UpdateState.Available -> UpdateDraft(
            installed = installed,
            headline = stringResource(R.string.update_available),
            detail = listOf(UpdateMessages.updateButton(state.release.versionName), state.note).filter { it.isNotBlank() }.joinToString("\n"),
            error = state.note.isNotBlank(),
            action = stringResource(R.string.update_action),
            working = false,
        )
        UpdateState.Checking -> UpdateDraft(installed, checking, "", false, null, true)
        is UpdateState.Downloading -> UpdateDraft(installed, state.message, "", false, null, true)
        is UpdateState.Installing -> UpdateDraft(installed, state.message, "", false, null, true)
        is UpdateState.Notice -> UpdateDraft(installed, state.message, "", state.error, null, false)
        UpdateState.Idle -> UpdateDraft(installed, "", "", false, null, false)
    }
}
