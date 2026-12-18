package dev.skyfall.ui

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.skyfall.SkyfallApp
import dev.skyfall.core.StandardEval
import dev.skyfall.model.ModelInstall
import dev.skyfall.model.ModelStatus
import dev.skyfall.model.ModelTransfer
import dev.skyfall.prefs.SkyfallPrefs
import dev.skyfall.update.UpdateMessages
import dev.skyfall.update.UpdateState

@Composable
fun SkyfallScreen() {
    val context = LocalContext.current
    val runtime = SkyfallApp.from(context).runtime
    val lifecycleOwner = LocalLifecycleOwner.current
    var page by remember { mutableStateOf(Page.Control) }
    var accessOn by remember { mutableStateOf(runtime.accessibilityEnabled()) }
    var command by remember { mutableStateOf("") }
    var dictateAfterGrant by remember { mutableStateOf(false) }
    var seenMicPrompt by remember { mutableIntStateOf(0) }
    val status by runtime.modelStatus.collectAsState()
    val transfer by runtime.modelTransfer.collectAsState()
    val runs by runtime.runs.collectAsState()
    val selfTest by runtime.selfTest.collectAsState()
    val busy by runtime.busy.collectAsState()
    val note by runtime.note.collectAsState()
    val listening by runtime.listening.collectAsState()
    val heard by runtime.heard.collectAsState()
    val micPrompt by runtime.micPrompt.collectAsState()

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) accessOn = runtime.accessibilityEnabled()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(heard) {
        if (heard.isNotBlank()) command = heard
    }

    val micPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val activity = context as? Activity
        if (granted && dictateAfterGrant) {
            dictateAfterGrant = false
            runtime.startDictation()
        } else {
            runtime.onMicResult(granted, activity)
        }
    }

    LaunchedEffect(micPrompt) {
        if (micPrompt > seenMicPrompt) {
            seenMicPrompt = micPrompt
            micPermission.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text("Skyfall", style = MaterialTheme.typography.headlineMedium)
            Text(
                "Experiment 1 · Pixel 8 Pro · fast path, then Gemma 4 E2B, then vision.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PageButton("Control", page == Page.Control) { page = Page.Control }
                PageButton("Benchmark", page == Page.Benchmark) { page = Page.Benchmark }
            }
            if (page == Page.Control) {
                ControlPage(
                    accessOn = accessOn,
                    status = status,
                    transfer = transfer,
                    useGpu = runtime.prefs.useGpu,
                    busy = busy,
                    command = command,
                    listening = listening,
                    onCommand = { command = it },
                    onAccess = { runtime.openAccessibilitySettings() },
                    onGpu = { runtime.setGpu(it) },
                    onDownload = { runtime.downloadModel() },
                    onImport = { runtime.importModel(it) },
                    onVoice = {
                        if (listening) {
                            runtime.stopVoice()
                        } else if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                            runtime.startDictation()
                        } else {
                            dictateAfterGrant = true
                            micPermission.launch(Manifest.permission.RECORD_AUDIO)
                        }
                    },
                    onRun = { runtime.runUtterance(command) },
                )
            } else {
                BenchmarkPage(
                    busy = busy,
                    runs = runs,
                    selfTest = selfTest,
                    note = note,
                    onRun = { runtime.runUtterance(it.utterance, it.id) },
                    onRunAll = { runtime.runBenchmark() },
                    onSelfTest = { runtime.runSelfTest() },
                    onExport = { runtime.exportLog() },
                )
            }
        }
    }
}

private enum class Page { Control, Benchmark }

@Composable
private fun UpdateSection() {
    val updater = SkyfallApp.from(LocalContext.current).updater
    val state by updater.state.collectAsState()
    val working = state is UpdateState.Checking ||
        state is UpdateState.Downloading ||
        state is UpdateState.Installing
    Section(title = "Updates") {
        Text(
            updater.installedLabel(),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        when (val current = state) {
            is UpdateState.Available -> {
                if (current.note.isNotBlank()) {
                    Text(current.note, color = MaterialTheme.colorScheme.error)
                }
                Button(
                    onClick = { updater.startUpdate() },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text(UpdateMessages.updateButton(current.release.versionName)) }
            }
            UpdateState.Checking -> Text("Checking for updates.")
            is UpdateState.Downloading -> Text(current.message)
            is UpdateState.Installing -> Text(current.message)
            is UpdateState.Notice -> Text(
                current.message,
                color = if (current.error) {
                    MaterialTheme.colorScheme.error
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
            )
            UpdateState.Idle -> Unit
        }
        OutlinedButton(
            onClick = { updater.checkFromButton() },
            enabled = !working,
            modifier = Modifier.fillMaxWidth(),
        ) { Text("Check for updates") }
    }
}

@Composable
private fun PageButton(label: String, selected: Boolean, onClick: () -> Unit) {
    if (selected) Button(onClick = onClick) { Text(label) } else OutlinedButton(onClick = onClick) { Text(label) }
}

@Composable
private fun ControlPage(
    accessOn: Boolean,
    status: ModelStatus,
    transfer: ModelTransfer,
    useGpu: Boolean,
    busy: Boolean,
    command: String,
    listening: Boolean,
    onCommand: (String) -> Unit,
    onAccess: () -> Unit,
    onGpu: (Boolean) -> Unit,
    onDownload: () -> Unit,
    onImport: (Uri) -> Unit,
    onVoice: () -> Unit,
    onRun: () -> Unit,
) {
    val importModel = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) onImport(uri)
    }
    val runtime = SkyfallApp.from(LocalContext.current).runtime
    UpdateSection()
    Section(title = "Accessibility") {
        Text(if (accessOn) "On" else "Off", color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(
            "The service reads the UI tree, taps, types, scrolls, and draws the status pill.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Button(onClick = onAccess) { Text(if (accessOn) "Accessibility settings" else "Turn on Skyfall") }
    }
    Section(title = "Gemma 4 E2B") {
        Text("${status.phase.name.lowercase()} · ${status.backendLabel}", color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(status.detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(status.modelPath, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
        if (status.phase == ModelStatus.Phase.MISSING) {
            Text(
                ModelInstall.WIFI_NOTE,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (transfer.message.isNotBlank()) {
                Text(
                    transfer.message,
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (transfer.running) {
                        MaterialTheme.colorScheme.onSurface
                    } else {
                        MaterialTheme.colorScheme.error
                    },
                )
            }
            Button(
                onClick = onDownload,
                enabled = !transfer.running,
                modifier = Modifier.fillMaxWidth(),
            ) { Text("Download model") }
            OutlinedButton(
                onClick = { importModel.launch(arrayOf("*/*")) },
                enabled = !transfer.running,
                modifier = Modifier.fillMaxWidth(),
            ) { Text("Import from file") }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            PageButton("CPU", !useGpu) { onGpu(false) }
            PageButton("GPU", useGpu) { onGpu(true) }
        }
        Text(
            "CPU is the default. Mali-G715 can corrupt JSON digits; use the benchmark self-test before trusting GPU.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    VisionFields(runtime.prefs)
    Section(title = "Command") {
        OutlinedTextField(
            value = command,
            onValueChange = onCommand,
            modifier = Modifier.fillMaxWidth(),
            label = { Text("Say or type a command") },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
            keyboardActions = KeyboardActions(onGo = { if (!busy) onRun() }),
            minLines = 2,
        )
        Text(
            "The accessibility button keeps listening after each command until you say stop or para, tap Stop, or stay quiet for 30 seconds. Voice here fills the field once.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = onVoice) { Text(if (listening) "Stop voice" else "Voice") }
            Button(onClick = onRun, enabled = !busy && command.isNotBlank()) { Text(if (busy) "Running" else "Run") }
        }
    }
}

@Composable
private fun VisionFields(prefs: SkyfallPrefs) {
    var provider by remember { mutableStateOf(prefs.vlmProvider) }
    var key by remember { mutableStateOf(prefs.vlmApiKey) }
    var model by remember { mutableStateOf(prefs.vlmModel) }
    var base by remember { mutableStateOf(prefs.vlmBaseUrl) }
    Section(title = "Vision fallback") {
        Text(
            "Used when the UI tree is thin or the question is about pixels. The key stays in local preferences.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            PageButton("Gemini", provider == SkyfallPrefs.PROVIDER_GEMINI) {
                provider = SkyfallPrefs.PROVIDER_GEMINI
                prefs.vlmProvider = provider
            }
            PageButton("OpenAI-compatible", provider == SkyfallPrefs.PROVIDER_OPENAI) {
                provider = SkyfallPrefs.PROVIDER_OPENAI
                prefs.vlmProvider = provider
            }
        }
        OutlinedTextField(
            value = key,
            onValueChange = {
                key = it
                prefs.vlmApiKey = it
            },
            modifier = Modifier.fillMaxWidth(),
            label = { Text("API key") },
            visualTransformation = PasswordVisualTransformation(),
            singleLine = true,
        )
        OutlinedTextField(
            value = model,
            onValueChange = {
                model = it
                prefs.vlmModel = it
            },
            modifier = Modifier.fillMaxWidth(),
            label = { Text(if (provider == SkyfallPrefs.PROVIDER_OPENAI) "Model (default gpt-4o-mini)" else "Model (default gemini-2.5-flash)") },
            singleLine = true,
        )
        if (provider == SkyfallPrefs.PROVIDER_OPENAI) {
            OutlinedTextField(
                value = base,
                onValueChange = {
                    base = it
                    prefs.vlmBaseUrl = it
                },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("Base URL") },
                singleLine = true,
            )
        }
    }
}

@Composable
private fun BenchmarkPage(
    busy: Boolean,
    runs: List<dev.skyfall.core.CommandRun>,
    selfTest: List<dev.skyfall.core.SelfTestResult>,
    note: String,
    onRun: (dev.skyfall.core.EvalCommand) -> Unit,
    onRunAll: () -> Unit,
    onSelfTest: () -> Unit,
    onExport: () -> Unit,
) {
    Section(title = "Five commands") {
        Text(
            "Fast-path steps must finish in under 2 seconds. The settle wait after opening an app is not counted.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        StandardEval.commands.forEach { command ->
            val latest = runs.firstOrNull { it.id == command.id }
            Column(verticalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.fillMaxWidth()) {
                Text(command.utterance, style = MaterialTheme.typography.titleSmall)
                Text(command.summary, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(passLabel(latest?.pass), color = MaterialTheme.colorScheme.onSurfaceVariant)
                OutlinedButton(onClick = { onRun(command) }, enabled = !busy) { Text("Run") }
            }
        }
        Button(onClick = onRunAll, enabled = !busy) { Text("Run all five") }
    }
    Section(title = "JSON self-test") {
        Text(
            "Five tool-call prompts. Switch CPU / GPU on the Control page and run again to compare validity and latency.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Button(onClick = onSelfTest, enabled = !busy) { Text("Run JSON self-test") }
        selfTest.forEach { result ->
            Text(
                "${result.backend}  ${result.id}  json=${result.jsonValid}  pass=${result.pass}  ttft=${result.ttftMs}ms  total=${result.totalMs}ms  ${result.detail}",
                fontFamily = FontFamily.Monospace,
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
    Section(title = "Log") {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = onExport, enabled = runs.isNotEmpty() || selfTest.isNotEmpty()) { Text("Copy JSON") }
        }
        if (note.isNotBlank()) {
            Text(note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (runs.isEmpty()) {
            Text("No commands yet.", color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        runs.forEach { run ->
            HorizontalDivider()
            Text("${run.utterance}  ·  ${passLabel(run.pass)}", style = MaterialTheme.typography.titleSmall)
            run.steps.forEach { step ->
                Text(
                    "#${step.step}  ${step.path}  ${step.action}  ttft=${step.ttftMs}ms  total=${step.totalMs}ms  pass=${step.pass}  ${step.detail}",
                    fontFamily = FontFamily.Monospace,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
    }
}

@Composable
private fun Section(title: String, content: @Composable () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
        Text(title, style = MaterialTheme.typography.titleMedium)
        content()
    }
}

@Composable
private fun passLabel(pass: Boolean?): String = when (pass) {
    true -> "pass"
    false -> "fail"
    null -> "not judged"
}

