package dev.skyfall.ui

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dev.skyfall.R
import dev.skyfall.core.CommandRun
import dev.skyfall.core.StepCopy
import dev.skyfall.core.StepLog
import dev.skyfall.core.StepPhrase

data class UpdateBannerUi(
    val title: String,
    val detail: String,
    val action: String?,
)

@Composable
fun ChatScreen(
    chip: String,
    chipReady: Boolean,
    runs: List<CommandRun>,
    draft: String,
    liveText: String?,
    listening: Boolean,
    level: Float,
    busy: Boolean,
    banner: UpdateBannerUi?,
    onDraft: (String) -> Unit,
    onMic: () -> Unit,
    onSend: () -> Unit,
    onSuggest: (String) -> Unit,
    onSettings: () -> Unit,
    onUpdate: () -> Unit,
    pulse: Boolean = true,
    modifier: Modifier = Modifier,
) {
    val ordered = runs.asReversed()
    val listState = rememberLazyListState()
    LaunchedEffect(ordered.lastOrNull()?.atEpochMs, liveText) {
        val last = ordered.size + if (liveText.isNullOrEmpty()) 0 else 1
        if (last > 0) listState.animateScrollToItem(last - 1)
    }
    Column(modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        if (banner != null) {
            UpdateBanner(banner, onUpdate, Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
        }
        TopBar(chip, chipReady, onSettings)
        Box(Modifier.weight(1f).fillMaxWidth()) {
            if (ordered.isEmpty() && liveText.isNullOrEmpty()) {
                EmptyState(onSuggest, Modifier.fillMaxSize())
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    items(ordered, key = { "${it.atEpochMs}-${it.utterance}-${it.steps.size}" }) { run ->
                        Turn(run)
                    }
                    if (!liveText.isNullOrEmpty()) {
                        item(key = "live") { UserBubble(liveText, listening = listening) }
                    }
                }
            }
        }
        Composer(
            draft = draft,
            listening = listening,
            level = level,
            canSend = !busy && draft.isNotBlank(),
            onDraft = onDraft,
            onMic = onMic,
            onSend = onSend,
            pulse = pulse,
        )
    }
}

@Composable
private fun TopBar(chip: String, ready: Boolean, onSettings: () -> Unit) {
    val settingsCd = stringResource(R.string.cd_settings)
    Row(
        modifier = Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 8.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            stringResource(R.string.wordmark),
            style = MaterialTheme.typography.titleLarge,
            color = MaterialTheme.colorScheme.onBackground,
            modifier = Modifier.weight(1f),
        )
        StatusChip(chip, ready)
        Spacer(Modifier.width(4.dp))
        Row(
            modifier = Modifier
                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                .clip(RoundedCornerShape(24.dp))
                .clickable(onClick = onSettings)
                .padding(horizontal = 8.dp)
                .semantics { contentDescription = settingsCd },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            SkyIcon(SkyIconKind.Settings, Modifier.size(22.dp), MaterialTheme.colorScheme.primary)
            Text(
                stringResource(R.string.settings),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary,
            )
        }
    }
}

@Composable
private fun StatusChip(label: String, ready: Boolean) {
    val dot = if (ready) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(MaterialTheme.colorScheme.surface)
            .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(999.dp))
            .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box(Modifier.size(7.dp).clip(CircleShape).background(dot))
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun UpdateBanner(banner: UpdateBannerUi, onUpdate: () -> Unit, modifier: Modifier = Modifier) {
    Surface(modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.primaryContainer) {
        Row(Modifier.padding(start = 16.dp, end = 8.dp, top = 10.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(banner.title, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onPrimaryContainer)
                if (banner.detail.isNotBlank()) {
                    Text(banner.detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onPrimaryContainer)
                }
            }
            if (banner.action != null) {
                TextButton(onClick = onUpdate) {
                    Text(banner.action, color = MaterialTheme.colorScheme.onPrimaryContainer)
                }
            }
        }
    }
}

@Composable
private fun EmptyState(onSuggest: (String) -> Unit, modifier: Modifier = Modifier) {
    val suggestions = listOf(
        stringResource(R.string.suggest_alarm),
        stringResource(R.string.suggest_bluetooth),
        stringResource(R.string.suggest_screen),
        stringResource(R.string.suggest_settings),
    )
    Column(
        modifier.padding(horizontal = 24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            Modifier.size(56.dp).clip(CircleShape).background(MaterialTheme.colorScheme.surface),
            contentAlignment = Alignment.Center,
        ) {
            SkyIcon(SkyIconKind.Mic, Modifier.size(26.dp), MaterialTheme.colorScheme.primary)
        }
        Spacer(Modifier.height(20.dp))
        Text(
            stringResource(R.string.empty_title),
            style = MaterialTheme.typography.headlineSmall,
            color = MaterialTheme.colorScheme.onBackground,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(8.dp))
        Text(
            stringResource(R.string.empty_body),
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(24.dp))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            suggestions.forEach { label ->
                Surface(
                    onClick = { onSuggest(label) },
                    shape = RoundedCornerShape(999.dp),
                    color = MaterialTheme.colorScheme.surface,
                    border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                ) {
                    Text(
                        label,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
            }
        }
    }
}

@Composable
private fun Turn(run: CommandRun) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        UserBubble(run.utterance, listening = false)
        if (run.steps.isNotEmpty()) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(20.dp),
                color = MaterialTheme.colorScheme.surface,
            ) {
                Column(Modifier.padding(horizontal = 14.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    run.steps.forEach { step -> StepRow(step) }
                }
            }
        }
    }
}

@Composable
private fun UserBubble(text: String, listening: Boolean) {
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.End) {
        if (listening) {
            Text(
                stringResource(R.string.listening),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(end = 6.dp, bottom = 4.dp),
            )
        }
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = MaterialTheme.colorScheme.primaryContainer,
            modifier = Modifier.widthIn(max = 300.dp),
        ) {
            Text(
                text,
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onPrimaryContainer,
            )
        }
    }
}

@Composable
private fun StepRow(step: StepLog) {
    val copy = StepPhrase.of(step)
    val sentence = if (copy == StepCopy.Failed && step.detail.isNotBlank()) {
        step.detail.trim().take(240)
    } else {
        stepSentence(copy)
    }
    val meta = stringResource(
        if (StepPhrase.onDevice(step.path)) R.string.meta_on_device else R.string.meta_vision,
        StepPhrase.duration(step.totalMs),
    )
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Box(
            Modifier.padding(top = 2.dp).size(28.dp).clip(CircleShape).background(MaterialTheme.colorScheme.background),
            contentAlignment = Alignment.Center,
        ) {
            SkyIcon(iconFor(copy), Modifier.size(16.dp), MaterialTheme.colorScheme.primary)
        }
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(sentence, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface)
            Text(meta, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun stepSentence(copy: StepCopy): String = when (copy) {
    is StepCopy.Opened -> stringResource(R.string.step_opened, copy.name)
    is StepCopy.Tapped -> stringResource(R.string.step_tapped, copy.label)
    is StepCopy.Scrolled -> stringResource(if (copy.up) R.string.step_scrolled_up else R.string.step_scrolled_down)
    is StepCopy.Typed -> stringResource(R.string.step_typed, copy.text)
    StepCopy.Back -> stringResource(R.string.step_back)
    StepCopy.Done -> stringResource(R.string.step_done)
    StepCopy.Home -> stringResource(R.string.step_home)
    is StepCopy.OpenedSettings -> if (copy.name.isBlank()) {
        stringResource(R.string.step_settings)
    } else {
        stringResource(R.string.step_opened, copy.name)
    }
    is StepCopy.Answer -> copy.text
    StepCopy.Cancelled -> stringResource(R.string.step_cancelled)
    StepCopy.Stopped -> stringResource(R.string.step_stopped)
    StepCopy.Failed -> stringResource(R.string.step_failed)
}

private fun iconFor(copy: StepCopy): SkyIconKind = when (copy) {
    is StepCopy.Opened, is StepCopy.OpenedSettings -> SkyIconKind.Open
    is StepCopy.Tapped -> SkyIconKind.Tap
    is StepCopy.Scrolled -> SkyIconKind.Scroll
    is StepCopy.Typed -> SkyIconKind.Type
    StepCopy.Back -> SkyIconKind.Back
    StepCopy.Done -> SkyIconKind.Answer
    StepCopy.Home -> SkyIconKind.Open
    is StepCopy.Answer -> SkyIconKind.Answer
    StepCopy.Cancelled, StepCopy.Stopped, StepCopy.Failed -> SkyIconKind.Alert
}

@Composable
private fun Composer(
    draft: String,
    listening: Boolean,
    level: Float,
    canSend: Boolean,
    onDraft: (String) -> Unit,
    onMic: () -> Unit,
    onSend: () -> Unit,
    pulse: Boolean,
) {
    val sendMode = !listening && draft.isNotBlank()
    val cd = stringResource(
        when {
            listening -> R.string.cd_stop_listening
            sendMode -> R.string.cd_send
            else -> R.string.cd_mic
        },
    )
    Row(
        Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 16.dp),
        verticalAlignment = Alignment.Bottom,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        BasicTextField(
            value = draft,
            onValueChange = { if (!listening) onDraft(it) },
            modifier = Modifier.weight(1f),
            textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onBackground),
            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
            maxLines = 4,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
            keyboardActions = KeyboardActions(onSend = { if (canSend) onSend() }),
            decorationBox = { inner ->
                Box(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 52.dp)
                        .clip(RoundedCornerShape(26.dp))
                        .background(MaterialTheme.colorScheme.surface)
                        .border(
                            1.dp,
                            if (listening) MaterialTheme.colorScheme.primary.copy(alpha = 0.45f) else MaterialTheme.colorScheme.outline,
                            RoundedCornerShape(26.dp),
                        )
                        .padding(horizontal = 18.dp, vertical = 14.dp),
                ) {
                    if (draft.isEmpty()) {
                        Text(
                            stringResource(R.string.composer_hint),
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    inner()
                }
            },
        )
        Box(Modifier.size(64.dp), contentAlignment = Alignment.Center) {
            if (listening) {
                if (pulse) {
                    PulsingMic(level = level, contentDescription = cd, onClick = onMic)
                } else {
                    StillMic(level = level, contentDescription = cd, onClick = onMic)
                }
            } else {
                IdleMic(sendMode = sendMode, contentDescription = cd, onClick = { if (sendMode) onSend() else onMic() })
            }
        }
    }
}

@Composable
private fun IdleMic(sendMode: Boolean, contentDescription: String, onClick: () -> Unit) {
    RoundAction(contentDescription, onClick) {
        SkyIcon(if (sendMode) SkyIconKind.Send else SkyIconKind.Mic, Modifier.size(24.dp), MaterialTheme.colorScheme.onPrimary)
    }
}

@Composable
private fun PulsingMic(level: Float, contentDescription: String, onClick: () -> Unit) {
    val transition = rememberInfiniteTransition(label = "listen")
    val breathe by transition.animateFloat(
        initialValue = 0.35f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(900), RepeatMode.Reverse),
        label = "pulse",
    )
    MicHalo(level, breathe, contentDescription, onClick)
}

@Composable
private fun StillMic(level: Float, contentDescription: String, onClick: () -> Unit) {
    MicHalo(level, 0.85f, contentDescription, onClick)
}

@Composable
private fun MicHalo(level: Float, breathe: Float, contentDescription: String, onClick: () -> Unit) {
    val ring = (0.35f + 0.65f * level.coerceIn(0f, 1f)) * breathe
    val halo = MaterialTheme.colorScheme.primary
    Box(contentAlignment = Alignment.Center) {
        Canvas(Modifier.size(64.dp)) {
            drawCircle(
                color = halo.copy(alpha = 0.18f + 0.28f * ring),
                radius = size.minDimension / 2f * (0.82f + 0.18f * ring),
            )
        }
        RoundAction(contentDescription, onClick) {
            SkyIcon(SkyIconKind.Stop, Modifier.size(22.dp), MaterialTheme.colorScheme.onPrimary)
        }
    }
}

@Composable
private fun RoundAction(contentDescription: String, onClick: () -> Unit, icon: @Composable () -> Unit) {
    Box(
        Modifier
            .size(56.dp)
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.primary)
            .clickable(onClick = onClick)
            .semantics { this.contentDescription = contentDescription },
        contentAlignment = Alignment.Center,
        content = { icon() },
    )
}
