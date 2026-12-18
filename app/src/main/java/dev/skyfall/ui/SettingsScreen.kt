package dev.skyfall.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import dev.skyfall.R
import dev.skyfall.core.CommandRun
import dev.skyfall.core.EvalCommand
import dev.skyfall.core.SelfTestResult
import dev.skyfall.core.StandardEval
import dev.skyfall.model.ModelStatus
import dev.skyfall.model.ModelTransfer
import dev.skyfall.prefs.SkyfallPrefs

data class VisionDraft(
    val provider: String,
    val apiKey: String,
    val model: String,
    val baseUrl: String,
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
    useGpu: Boolean,
    vision: VisionDraft,
    update: UpdateDraft,
    busy: Boolean,
    runs: List<CommandRun>,
    selfTest: List<SelfTestResult>,
    note: String,
    onBack: () -> Unit,
    onAccess: () -> Unit,
    onGpu: (Boolean) -> Unit,
    onDownload: () -> Unit,
    onImport: () -> Unit,
    onVision: (VisionDraft) -> Unit,
    onCheckUpdate: () -> Unit,
    onStartUpdate: () -> Unit,
    onRun: (EvalCommand) -> Unit,
    onRunAll: () -> Unit,
    onSelfTest: () -> Unit,
    onExport: () -> Unit,
    modifier: Modifier = Modifier,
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
        }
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
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Choice(stringResource(R.string.model_cpu), !useGpu) { onGpu(false) }
                Choice(stringResource(R.string.model_gpu), useGpu) { onGpu(true) }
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
        Group(stringResource(R.string.section_developer)) {
            Text(stringResource(R.string.developer_body), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            OutlinedButton(
                onClick = onExport,
                enabled = runs.isNotEmpty() || selfTest.isNotEmpty(),
                shape = RoundedCornerShape(14.dp),
            ) { Text(stringResource(R.string.copy_json)) }
            if (runs.isEmpty()) {
                Text(stringResource(R.string.no_commands), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            runs.forEach { run ->
                Text(run.utterance, style = MaterialTheme.typography.titleSmall)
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
        Group(stringResource(R.string.section_advanced)) {
            Text(stringResource(R.string.advanced_note), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(stringResource(R.string.five_commands), style = MaterialTheme.typography.titleMedium)
            Text(stringResource(R.string.five_note), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            StandardEval.commands.forEach { command ->
                val latest = runs.firstOrNull { it.id == command.id }
                Column(verticalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.fillMaxWidth()) {
                    Text(command.utterance, style = MaterialTheme.typography.titleSmall)
                    Text(command.summary, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(passLabel(latest?.pass), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    OutlinedButton(onClick = { onRun(command) }, enabled = !busy, shape = RoundedCornerShape(14.dp)) {
                        Text(stringResource(R.string.run))
                    }
                }
            }
            Button(onClick = onRunAll, enabled = !busy, shape = RoundedCornerShape(14.dp)) { Text(stringResource(R.string.run_all)) }
            HorizontalDivider(color = MaterialTheme.colorScheme.outline)
            Text(stringResource(R.string.self_test), style = MaterialTheme.typography.titleMedium)
            Text(stringResource(R.string.self_test_note), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Button(onClick = onSelfTest, enabled = !busy, shape = RoundedCornerShape(14.dp)) { Text(stringResource(R.string.run_self_test)) }
            selfTest.forEach { result ->
                Text(
                    "${result.backend}  ${result.id}  json=${result.jsonValid}  pass=${result.pass}  ttft=${result.ttftMs}ms  total=${result.totalMs}ms  ${result.detail}",
                    fontFamily = FontFamily.Monospace,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outline)
            Text(stringResource(R.string.log), style = MaterialTheme.typography.titleMedium)
            OutlinedButton(onClick = onExport, enabled = runs.isNotEmpty() || selfTest.isNotEmpty(), shape = RoundedCornerShape(14.dp)) {
                Text(stringResource(R.string.copy_json))
            }
            if (note.isNotBlank()) {
                Text(note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (runs.isEmpty()) {
                Text(stringResource(R.string.no_commands), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            runs.forEach { run ->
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
}

@Composable
private fun VisionGroup(initial: VisionDraft, onVision: (VisionDraft) -> Unit) {
    var provider by remember(initial.provider) { mutableStateOf(initial.provider) }
    var key by remember(initial.apiKey) { mutableStateOf(initial.apiKey) }
    var model by remember(initial.model) { mutableStateOf(initial.model) }
    var base by remember(initial.baseUrl) { mutableStateOf(initial.baseUrl) }
    fun push() = onVision(VisionDraft(provider, key, model, base))
    Group(stringResource(R.string.section_vision)) {
        Text(stringResource(R.string.vision_body), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Choice(stringResource(R.string.provider_gemini), provider == SkyfallPrefs.PROVIDER_GEMINI) {
                provider = SkyfallPrefs.PROVIDER_GEMINI
                push()
            }
            Choice(stringResource(R.string.provider_openai), provider == SkyfallPrefs.PROVIDER_OPENAI) {
                provider = SkyfallPrefs.PROVIDER_OPENAI
                push()
            }
        }
        OutlinedTextField(
            value = key,
            onValueChange = {
                key = it
                push()
            },
            modifier = Modifier.fillMaxWidth(),
            label = { Text(stringResource(R.string.api_key)) },
            visualTransformation = PasswordVisualTransformation(),
            singleLine = true,
            shape = RoundedCornerShape(14.dp),
        )
        OutlinedTextField(
            value = model,
            onValueChange = {
                model = it
                push()
            },
            modifier = Modifier.fillMaxWidth(),
            label = {
                Text(stringResource(if (provider == SkyfallPrefs.PROVIDER_OPENAI) R.string.model_openai_hint else R.string.model_gemini_hint))
            },
            singleLine = true,
            keyboardOptions = KeyboardOptions.Default,
            shape = RoundedCornerShape(14.dp),
        )
        if (provider == SkyfallPrefs.PROVIDER_OPENAI) {
            OutlinedTextField(
                value = base,
                onValueChange = {
                    base = it
                    push()
                },
                modifier = Modifier.fillMaxWidth(),
                label = { Text(stringResource(R.string.base_url)) },
                singleLine = true,
                shape = RoundedCornerShape(14.dp),
            )
        }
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
private fun passLabel(pass: Boolean?): String = stringResource(
    when (pass) {
        true -> R.string.pass_label
        false -> R.string.fail_label
        null -> R.string.not_judged
    },
)
