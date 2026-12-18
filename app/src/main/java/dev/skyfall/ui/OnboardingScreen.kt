package dev.skyfall.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.skyfall.R

@Composable
fun OnboardingScreen(
    step: Int,
    accessOn: Boolean,
    micOn: Boolean,
    modelReady: Boolean,
    transferMessage: String,
    transferRunning: Boolean,
    onSkip: () -> Unit,
    onEnableAccess: () -> Unit,
    onAllowMic: () -> Unit,
    onDownload: () -> Unit,
    onBack: () -> Unit,
    onContinue: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val index = step.coerceIn(0, 2)
    Column(
        modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .padding(horizontal = 24.dp, vertical = 12.dp),
    ) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            TextButton(onClick = onSkip) { Text(stringResource(R.string.skip)) }
        }
        Spacer(Modifier.height(12.dp))
        StepDots(index)
        Spacer(Modifier.height(28.dp))
        Text(
            stringResource(R.string.onboard_kicker, index + 1),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.primary,
        )
        Spacer(Modifier.height(12.dp))
        AnimatedContent(
            targetState = index,
            transitionSpec = { fadeIn() togetherWith fadeOut() },
            label = "onboard",
        ) { page ->
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(titleFor(page), style = MaterialTheme.typography.headlineSmall, color = MaterialTheme.colorScheme.onBackground)
                Text(bodyFor(page), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                when (page) {
                    0 -> if (accessOn) ReadyLine(stringResource(R.string.onboard_access_on))
                    1 -> if (micOn) ReadyLine(stringResource(R.string.onboard_mic_on))
                    else -> ModelProgress(modelReady, transferMessage, transferRunning)
                }
            }
        }
        Spacer(Modifier.weight(1f))
        val goalMet = when (index) {
            0 -> accessOn
            1 -> micOn
            else -> modelReady
        }
        Button(
            onClick = {
                when (index) {
                    0 -> if (accessOn) onContinue() else onEnableAccess()
                    1 -> if (micOn) onContinue() else onAllowMic()
                    else -> if (modelReady) onContinue() else onDownload()
                }
            },
            enabled = goalMet || !transferRunning || index < 2,
            modifier = Modifier.fillMaxWidth().height(52.dp),
            shape = RoundedCornerShape(16.dp),
        ) { Text(primaryLabel(index, accessOn, micOn, modelReady, transferRunning)) }
        if (!goalMet) {
            TextButton(onClick = onContinue, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(if (index == 2) R.string.continue_label else R.string.not_now))
            }
        } else if (index > 0) {
            TextButton(onClick = onBack, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.cd_back))
            }
        }
        Spacer(Modifier.height(8.dp))
    }
}

@Composable
private fun titleFor(step: Int): String = stringResource(
    when (step) {
        0 -> R.string.onboard_title_access
        1 -> R.string.onboard_title_mic
        else -> R.string.onboard_title_model
    },
)

@Composable
private fun bodyFor(step: Int): String = stringResource(
    when (step) {
        0 -> R.string.onboard_body_access
        1 -> R.string.onboard_body_mic
        else -> R.string.onboard_body_model
    },
)

@Composable
private fun primaryLabel(step: Int, accessOn: Boolean, micOn: Boolean, modelReady: Boolean, running: Boolean): String =
    when (step) {
        0 -> stringResource(if (accessOn) R.string.continue_label else R.string.onboard_enable)
        1 -> stringResource(if (micOn) R.string.continue_label else R.string.onboard_allow_mic)
        else -> when {
            modelReady -> stringResource(R.string.start)
            running -> stringResource(R.string.onboard_download)
            else -> stringResource(R.string.onboard_download)
        }
    }

@Composable
private fun StepDots(index: Int) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        repeat(3) { dot ->
            Box(
                Modifier
                    .size(if (dot == index) 22.dp else 8.dp, 8.dp)
                    .clip(CircleShape)
                    .background(if (dot <= index) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline),
            )
        }
    }
}

@Composable
private fun ReadyLine(text: String) {
    Text(text, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
}

@Composable
private fun ModelProgress(ready: Boolean, message: String, running: Boolean) {
    if (ready) {
        ReadyLine(stringResource(R.string.onboard_model_ready))
        return
    }
    Text(stringResource(R.string.wifi_note), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    if (message.isNotBlank()) {
        Text(
            message,
            style = MaterialTheme.typography.bodyMedium,
            color = if (running) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.error,
        )
    }
    if (running) {
        val percent = Regex("(\\d{1,3})%").find(message)?.groupValues?.get(1)?.toIntOrNull()
        if (percent == null) {
            LinearProgressIndicator(Modifier.fillMaxWidth().clip(RoundedCornerShape(99.dp)))
        } else {
            LinearProgressIndicator(
                progress = { percent.coerceIn(0, 100) / 100f },
                modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(99.dp)),
            )
        }
    }
}
