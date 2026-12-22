package com.coding.assistant.ui.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.coding.assistant.R
import com.coding.assistant.monitor.ResourceMonitor
import com.coding.assistant.ui.theme.ElectricBlue
import com.coding.assistant.ui.theme.MatrixGreen
import com.coding.assistant.ui.theme.PulsingRed
import com.coding.assistant.ui.theme.TerminalAmber
import com.coding.assistant.ui.theme.TextSecondary

@Composable
fun UsageBar(usage: ResourceMonitor.Usage, onNpu: Boolean, tokensPerSecond: Float, modifier: Modifier = Modifier) {
    Row(
        modifier = modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        UsageCell(stringResource(R.string.cpu), usage.cpu, MatrixGreen, Modifier.weight(1f))
        usage.gpu?.let { UsageCell(stringResource(R.string.gpu), it, TerminalAmber, Modifier.weight(1f)) }
        UsageCell(stringResource(R.string.ram), usage.ram, PulsingRed, Modifier.weight(1f))
        if (tokensPerSecond > 0f) {
            Text(
                stringResource(R.string.tokens_per_second, tokensPerSecond) + if (onNpu) " " + stringResource(R.string.npu) else "",
                style = MaterialTheme.typography.labelSmall,
                color = ElectricBlue,
            )
        }
    }
}

@Composable
private fun UsageCell(label: String, value: Int, color: Color, modifier: Modifier) {
    val fraction by animateFloatAsState((value / 100f).coerceIn(0f, 1f), tween(600), label = label)
    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(label, style = MaterialTheme.typography.labelSmall, color = color)
        LinearProgressIndicator(
            progress = { fraction },
            color = color,
            trackColor = color.copy(alpha = 0.15f),
            gapSize = 0.dp,
            drawStopIndicator = {},
            modifier = Modifier.weight(1f).height(3.dp),
        )
        Text(stringResource(R.string.percent, value), style = MaterialTheme.typography.labelSmall, color = TextSecondary)
    }
}
