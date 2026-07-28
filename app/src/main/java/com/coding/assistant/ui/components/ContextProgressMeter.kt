package com.coding.assistant.ui.components

import androidx.compose.animation.core.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.unit.dp
import com.coding.assistant.ui.theme.*

@Composable
fun ContextProgressMeter(
    utilization: Float,
    isCompressing: Boolean = false,
    contextWindow: Int = 4096,
    decodeTps: Float = 0f,
    modifier: Modifier = Modifier,
) {
    // Honest label: the real working context the engine allocated (RAM-sized), not the
    // model's max trained context. e.g. "12K" for a 12,288-token window.
    val windowLabel = if (contextWindow >= 1000) "${(contextWindow + 500) / 1000}K" else "$contextWindow"
    val progressColor = when {
        isCompressing -> PulsingRed
        utilization < 0.60f -> ContextGreen
        utilization < 0.85f -> ContextAmber
        else -> ContextRed
    }

    val infiniteTransition = rememberInfiniteTransition(label = "compressPulse")
    val pulseAlpha by infiniteTransition.animateFloat(
        initialValue = 0.4f,
        targetValue = 1.0f,
        animationSpec = infiniteRepeatable(
            animation = tween(600, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "pulseAlpha",
    )

    val displayColor = if (isCompressing) {
        progressColor.copy(alpha = pulseAlpha)
    } else {
        progressColor
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = if (decodeTps > 0.1f) "Context · %.1f tok/s".format(decodeTps) else "Context",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = if (isCompressing) "COMPRESSING..."
                       else "${(utilization * 100).toInt()}% of $windowLabel",
                style = MaterialTheme.typography.labelSmall,
                color = displayColor,
            )
        }

        LinearProgressIndicator(
            progress = { utilization.coerceIn(0f, 1f) },
            modifier = Modifier
                .fillMaxWidth()
                .height(4.dp)
                .clip(MaterialTheme.shapes.extraSmall),
            color = displayColor,
            trackColor = NeuralSurfaceVariant,
            strokeCap = StrokeCap.Round,
        )
    }
}
