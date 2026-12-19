package dev.skyfall.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.RequiresApi
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.skyfall.R
import dev.skyfall.runtime.ReportState
import dev.skyfall.runtime.ReportStatus
import dev.skyfall.core.CommandRun
import dev.skyfall.core.GeminiModel
import dev.skyfall.model.VisionClient
import dev.skyfall.model.testGemini
import dev.skyfall.model.ModelStatus
import dev.skyfall.model.ModelTransfer
import dev.skyfall.prefs.SkyfallPrefs
import dev.skyfall.voice.OfflineSpeechPack
import dev.skyfall.voice.OfflineSpeechPack.Status
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

data class VisionDraft(
    val provider: String,
    val apiKey: String,
    val model: String,
    val baseUrl: String,
    val navigationAdvice: Boolean = false,
)

data class UpdateDraft(
    val installed: String,
    val headline: String,
    val detail: String,
    val error: Boolean,
    val action: String?,
    val working: Boolean,
)

@Composable
fun SettingsScreen(
    accessOn: Boolean,
    status: ModelStatus,
    transfer: ModelTransfer,
    vision: VisionDraft,
    update: UpdateDraft,
    busy: Boolean,
    runs: List<CommandRun>,
    note: String,
    onBack: () -> Unit,
    onAccess: () -> Unit,
    onDownload: () -> Unit,
    onImport: () -> Unit,
    onVision: (VisionDraft) -> Unit,
    onCheckUpdate: () -> Unit,
    onStartUpdate: () -> Unit,
    onExport: () -> Unit,
    report: ReportState = ReportState(ReportStatus.OFF),
    onStartReport: () -> Unit = {},
    onStopReport: () -> Unit = {},
    onRetryReport: () -> Unit = {},
    modifier: Modifier = Modifier,
    allowSystemSpeech: Boolean = false,
    onSystemSpeech: (Boolean) -> Unit = {},
) {
    val backCd = stringResource(R.string.cd_back)
    Column(
        modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(
                onClick = onBack,
                modifier = Modifier.semantics { contentDescription = backCd },
            ) {
                SkyIcon(SkyIconKind.Back, Modifier.size(18.dp), MaterialTheme.colorScheme.primary)
                Text(stringResource(R.string.cd_back))
            }
        }
        Text(stringResource(R.string.settings), style = MaterialTheme.typography.headlineSmall)
        Group(stringResource(R.string.section_phone)) {
            Text(stringResource(R.string.accessibility_title), style = MaterialTheme.typography.titleMedium)
            Text(
                if (accessOn) stringResource(R.string.on) else stringResource(R.string.off),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(stringResource(R.string.accessibility_body), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Button(onClick = onAccess, shape = RoundedCornerShape(14.dp)) {
                Text(stringResource(if (accessOn) R.string.accessibility_settings else R.string.turn_on_skyfall))
            }
            if (Build.VERSION.SDK_INT >= 33) SpeechPackControls()
            Row(
                modifier = Modifier.fillMaxWidth().toggleable(
                    value = allowSystemSpeech,
                    role = Role.Switch,
                    onValueChange = onSystemSpeech,
                ),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    stringResource(R.string.system_speech),
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.titleMedium,
                )
                Switch(checked = allowSystemSpeech, onCheckedChange = null)
            }
            Text(stringResource(R.string.system_speech_body), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        ContactControls(busy)
        Group(stringResource(R.string.section_model)) {
            Text(phaseLabel(status.phase), style = MaterialTheme.typography.titleMedium)
            if (status.detail.isNotBlank()) {
                Text(status.detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (status.modelPath.isNotBlank()) {
                Text(status.modelPath, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (status.phase == ModelStatus.Phase.MISSING) {
                Text(stringResource(R.string.wifi_note), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (transfer.message.isNotBlank()) {
                    Text(
                        transfer.message,
                        color = if (transfer.running) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.error,
                    )
                }
                Button(onClick = onDownload, enabled = !transfer.running, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp)) {
                    Text(stringResource(R.string.download_model))
                }
                OutlinedButton(onClick = onImport, enabled = !transfer.running, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp)) {
                    Text(stringResource(R.string.import_model))
                }
            }
            Text(stringResource(R.string.model_cpu_note), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        VisionGroup(vision, onVision)
        Group(stringResource(R.string.section_updates)) {
            Text(update.installed, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (update.headline.isNotBlank()) {
                Text(update.headline, style = MaterialTheme.typography.titleSmall, color = if (update.error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
            }
            if (update.detail.isNotBlank()) {
                Text(update.detail, style = MaterialTheme.typography.bodySmall, color = if (update.error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (update.action != null) {
                Button(onClick = onStartUpdate, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp)) {
                    Text(update.action)
                }
            }
            OutlinedButton(onClick = onCheckUpdate, enabled = !update.working, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp)) {
                Text(stringResource(R.string.check_updates))
            }
        }
        Group(stringResource(R.string.test_report)) {
            Text(stringResource(R.string.report_details), style = MaterialTheme.typography.bodySmall)
            if (report.active) {
                val deadline = java.text.DateFormat.getDateTimeInstance(
                    java.text.DateFormat.SHORT, java.text.DateFormat.SHORT,
                ).format(java.util.Date(report.until))
                val label = when (report.status) {
                    ReportStatus.SAVED -> R.string.report_saved
                    ReportStatus.ERROR -> R.string.report_error
                    else -> R.string.report_writing
                }
                Text(stringResource(label, report.count, deadline), style = MaterialTheme.typography.bodyMedium)
                if (report.status == ReportStatus.ERROR) {
                    OutlinedButton(onClick = onRetryReport) { Text(stringResource(R.string.report_retry)) }
                }
                OutlinedButton(onClick = onStopReport) { Text(stringResource(R.string.report_stop)) }
            } else {
                if (report.status == ReportStatus.SETUP_FAILED || report.status == ReportStatus.EXPIRED) {
                    Text(stringResource(if (report.status == ReportStatus.EXPIRED) R.string.report_expired else R.string.report_setup_failed))
                }
                OutlinedButton(onClick = onStartReport, enabled = !busy) {
                    Text(stringResource(R.string.report_start))
                }
            }
        }
        Group(stringResource(R.string.section_developer)) {
            Text(stringResource(R.string.developer_body), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            OutlinedButton(
                onClick = onExport,
                enabled = runs.isNotEmpty(),
                shape = RoundedCornerShape(14.dp),
            ) { Text(stringResource(R.string.copy_json)) }
            if (runs.isEmpty()) {
                Text(stringResource(R.string.no_commands), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            runs.forEach { run ->
                Text(run.utterance, style = MaterialTheme.typography.titleSmall)
                run.trace?.let { trace ->
                    val screens = trace.screens.joinToString(" → ") { "${it.area} (${it.kept}/${it.inspected})" }
                    Text(
                        "${trace.kind} · ${trace.engines.joinToString(" → ")} · ${trace.durationMs} ms" +
                            if (screens.isEmpty()) "" else "\n$screens",
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                    )
                }
                run.steps.forEach { step ->
                    Text(
                        "${step.path}  ${step.parsed.ifBlank { step.action }}",
                        fontFamily = FontFamily.Monospace,
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Text(
                        stringResource(R.string.developer_prompt),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        step.prompt.ifBlank { stringResource(R.string.developer_not_sent) },
                        fontFamily = FontFamily.Monospace,
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Text(
                        stringResource(R.string.developer_raw),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        step.raw.ifBlank { stringResource(R.string.developer_not_sent) },
                        fontFamily = FontFamily.Monospace,
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Text(
                        "${stringResource(R.string.developer_result)}  ${step.detail}",
                        fontFamily = FontFamily.Monospace,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        }
        if (note.isNotBlank()) {
            Text(note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun ContactControls(busy: Boolean) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    fun allowed() = context.checkSelfPermission(Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED
    var granted by remember { mutableStateOf(allowed()) }
    var denied by remember { mutableStateOf(false) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { result ->
        granted = result
        denied = !result
    }
    DisposableEffect(owner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                granted = allowed()
                if (granted) denied = false
            }
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }
    Group(stringResource(R.string.section_contacts)) {
        Text(stringResource(R.string.contacts_title), style = MaterialTheme.typography.titleMedium)
        Text(
            stringResource(R.string.contacts_body),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (!granted) {
            OutlinedButton(
                enabled = !busy,
                onClick = { permission.launch(Manifest.permission.READ_CONTACTS) },
                shape = RoundedCornerShape(14.dp),
            ) { Text(stringResource(R.string.contacts_allow)) }
        }
        if (granted || denied) {
            Text(
                stringResource(if (granted) R.string.contacts_enabled else R.string.contacts_denied),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedButton(
                enabled = !busy,
                onClick = {
                    val uri = Uri.fromParts("package", context.packageName, null)
                    context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, uri))
                },
                shape = RoundedCornerShape(14.dp),
            ) { Text(stringResource(R.string.contacts_manage)) }
        }
    }
}

@RequiresApi(33)
@Composable
private fun SpeechPackControls() {
    val context = LocalContext.current.applicationContext
    val language = LocalConfiguration.current.locales[0].toLanguageTag()
    var status by remember(language) { mutableStateOf(Status.CHECKING) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(language) { status = OfflineSpeechPack.check(context, language) }
    fun refresh(download: Boolean) {
        if (status == Status.CHECKING || download && status != Status.AVAILABLE) return
        status = Status.CHECKING
        scope.launch { status = OfflineSpeechPack.check(context, language, download) }
    }

    Text(stringResource(R.string.speech_pack_title, language), style = MaterialTheme.typography.titleMedium)
    Text(stringResource(status.message), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    if (status == Status.AVAILABLE) {
        Button(onClick = { refresh(download = true) }, shape = RoundedCornerShape(14.dp)) {
            Text(stringResource(R.string.speech_pack_download))
        }
    }
    OutlinedButton(onClick = { refresh(download = false) }, enabled = status != Status.CHECKING, shape = RoundedCornerShape(14.dp)) {
        Text(stringResource(R.string.speech_pack_check))
    }
}

@Composable
private fun VisionGroup(initial: VisionDraft, onVision: (VisionDraft) -> Unit) {
    var provider by remember(initial.provider) { mutableStateOf(initial.provider) }
    var key by remember(initial.apiKey) { mutableStateOf(initial.apiKey) }
    var model by remember(initial.model) { mutableStateOf(initial.model) }
    var base by remember(initial.baseUrl) { mutableStateOf(initial.baseUrl) }
    var advice by remember(initial.navigationAdvice) { mutableStateOf(initial.navigationAdvice) }
    fun push() = onVision(VisionDraft(provider, key, model, base, advice))
    fun changeProvider(next: String) {
        if (next == provider) return
        provider = next
        key = ""
        model = ""
        advice = false
        push()
    }
    Group(stringResource(R.string.section_vision)) {
        Text(stringResource(R.string.vision_body), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Choice(stringResource(R.string.provider_gemini), provider == SkyfallPrefs.PROVIDER_GEMINI) {
                changeProvider(SkyfallPrefs.PROVIDER_GEMINI)
            }
            Choice(stringResource(R.string.provider_openai), provider == SkyfallPrefs.PROVIDER_OPENAI) {
                changeProvider(SkyfallPrefs.PROVIDER_OPENAI)
            }
        }
        Text(stringResource(R.string.vision_key_scope), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (provider == SkyfallPrefs.PROVIDER_OPENAI) {
            OutlinedTextField(
                value = base,
                onValueChange = {
                    if (base.trim().trimEnd('/') != it.trim().trimEnd('/')) {
                        key = ""
                        advice = false
                    }
                    base = it
                    push()
                },
                modifier = Modifier.fillMaxWidth(),
                label = { Text(stringResource(R.string.base_url)) },
                singleLine = true,
                shape = RoundedCornerShape(14.dp),
            )
        }
        OutlinedTextField(
            value = key,
            onValueChange = {
                key = it
                if (key.isBlank()) advice = false
                push()
            },
            modifier = Modifier.fillMaxWidth(),
            label = { Text(stringResource(R.string.api_key)) },
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            singleLine = true,
            shape = RoundedCornerShape(14.dp),
        )
        if (provider == SkyfallPrefs.PROVIDER_GEMINI) {
            GeminiControls(model, key) {
                model = it
                push()
            }
        } else {
            ModelInput(model, R.string.model_openai_hint) {
                model = it
                push()
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth().toggleable(
                value = advice,
                enabled = key.isNotBlank(),
                role = Role.Switch,
                onValueChange = {
                    advice = it
                    push()
                },
            ),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                stringResource(R.string.vision_navigation_advice),
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.titleMedium,
            )
            Switch(checked = advice, enabled = key.isNotBlank(), onCheckedChange = null)
        }
        Text(stringResource(R.string.vision_navigation_body), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun Group(title: String, content: @Composable () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(title, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = 4.dp))
        Surface(shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surface, modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) { content() }
        }
    }
}

@Composable
private fun Choice(label: String, selected: Boolean, onClick: () -> Unit) {
    if (selected) {
        Button(onClick = onClick, shape = RoundedCornerShape(14.dp)) { Text(label) }
    } else {
        OutlinedButton(onClick = onClick, shape = RoundedCornerShape(14.dp)) { Text(label) }
    }
}

@Composable
private fun phaseLabel(phase: ModelStatus.Phase): String = stringResource(
    when (phase) {
        ModelStatus.Phase.READY -> R.string.phase_ready
        ModelStatus.Phase.WARMING -> R.string.phase_starting
        ModelStatus.Phase.MISSING -> R.string.phase_missing
        ModelStatus.Phase.FAILED -> R.string.phase_failed
    },
)

@Composable
private fun ModelInput(value: String, hint: Int, onValueChange: (String) -> Unit) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = Modifier.fillMaxWidth(),
        label = { Text(stringResource(hint)) },
        singleLine = true,
        shape = RoundedCornerShape(14.dp),
    )
}

@Composable
private fun GeminiControls(model: String, apiKey: String, onModel: (String) -> Unit) {
    val context = LocalContext.current.applicationContext
    val current = if (model.isBlank()) GeminiModel.default else GeminiModel.known(model)
    var custom by remember { mutableStateOf(current == null) }
    var expanded by remember { mutableStateOf(false) }
    val customLabel = stringResource(R.string.gemini_custom)
    val selected = if (custom) customLabel else current?.label ?: customLabel
    val resolved = model.trim().ifBlank { GeminiModel.default.id }
    val scope = rememberCoroutineScope()
    val client = remember(apiKey, resolved) { VisionClient() }
    DisposableEffect(client) { onDispose { client.cancel() } }
    var testing by remember(client) { mutableStateOf(false) }
    var result by remember(client) { mutableStateOf("") }

    Text(stringResource(R.string.gemini_model), style = MaterialTheme.typography.titleMedium)
    Box(modifier = Modifier.fillMaxWidth()) {
        OutlinedButton(
            onClick = { expanded = true },
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(14.dp),
        ) {
            Text(selected, modifier = Modifier.weight(1f))
            Text("▾")
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            for (option in GeminiModel.entries) {
                DropdownMenuItem(
                    text = { Text(option.label) },
                    onClick = {
                        expanded = false
                        custom = false
                        onModel(option.id)
                    },
                )
            }
            DropdownMenuItem(
                text = { Text(customLabel) },
                onClick = {
                    expanded = false
                    custom = true
                },
            )
        }
    }
    if (custom) ModelInput(model, R.string.model_gemini_hint, onModel)
    Text(stringResource(R.string.gemini_test_body), style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant)
    OutlinedButton(
        enabled = apiKey.isNotBlank() && !testing,
        shape = RoundedCornerShape(14.dp),
        onClick = {
            testing = true
            result = ""
            val key = apiKey.trim()
            scope.launch {
                try {
                    val answer = testGemini(context, resolved, key, client)
                    result = when {
                        answer.error != null -> answer.error + (answer.trace?.httpStatus?.let { " (HTTP $it)" } ?: "")
                        answer.text.trim().trimEnd('.').equals("blue", true) ->
                            context.getString(R.string.gemini_test_ok, answer.totalMs)
                        else -> context.getString(R.string.gemini_test_unverified)
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    result = context.getString(R.string.gemini_test_failed)
                } finally {
                    testing = false
                }
            }
        },
    ) { Text(stringResource(if (testing) R.string.gemini_testing else R.string.gemini_test)) }
    if (result.isNotEmpty()) Text(result, style = MaterialTheme.typography.bodyMedium)
}
