package com.coding.assistant.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.coding.assistant.R
import com.coding.assistant.ui.theme.ContextAmber
import com.coding.assistant.ui.theme.ContextGreen
import com.coding.assistant.ui.theme.ContextRed
import com.coding.assistant.ui.theme.ElectricBlue
import com.coding.assistant.ui.theme.NeuralSurfaceVariant
import com.coding.assistant.ui.theme.TextTertiary

@Composable
fun ContextProgressMeter(utilization: Float, isCompressing: Boolean, contextWindow: Int, modifier: Modifier = Modifier) {
    val fraction by animateFloatAsState(utilization.coerceIn(0f, 1f), label = "context")
    val color by animateColorAsState(
        when {
            isCompressing -> ElectricBlue
            utilization < 0.6f -> ContextGreen
            utilization < 0.85f -> ContextAmber
            else -> ContextRed
        },
        label = "contextColor",
    )
    val bar = Modifier.height(3.dp)
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        if (isCompressing) {
            LinearProgressIndicator(color = color, trackColor = NeuralSurfaceVariant, modifier = bar.weight(1f))
        } else {
            LinearProgressIndicator(
                progress = { fraction }, color = color, trackColor = NeuralSurfaceVariant,
                gapSize = 0.dp, drawStopIndicator = {}, modifier = bar.weight(1f),
            )
        }
        Text(
            if (isCompressing) stringResource(R.string.compressing)
            else stringResource(R.string.context_usage, (utilization * 100).toInt(), shortTokens(contextWindow)),
            style = MaterialTheme.typography.labelSmall,
            color = TextTertiary,
            modifier = Modifier.padding(start = 8.dp),
        )
    }
}
