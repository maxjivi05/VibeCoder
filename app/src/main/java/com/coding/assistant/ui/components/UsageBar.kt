package com.coding.assistant.ui.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.coding.assistant.monitor.ResourceMonitor
import com.coding.assistant.ui.theme.*

/** Compact NPU / CPU / GPU usage strip shown at the very top of the chat screen. */
@Composable
fun UsageBar(
    usage: ResourceMonitor.Usage,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 6.dp, vertical = 3.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        UsageCell("NPU", usage.npu, ElectricBlue, Modifier.weight(1f))
        UsageCell("GPU", usage.gpu, TerminalAmber, Modifier.weight(1f))
        UsageCell("CPU", usage.cpu, MatrixGreen, Modifier.weight(1f))
        UsageCell("RAM", usage.ram, PulsingRed, Modifier.weight(1f))
    }
}

@Composable
private fun UsageCell(
    label: String,
    value: Int,
    color: Color,
    modifier: Modifier = Modifier,
) {
    val pct by animateFloatAsState(
        targetValue = (value / 100f).coerceIn(0f, 1f),
        label = "usage-$label",
    )
    Surface(
        color = NeuralSurface,
        shape = RoundedCornerShape(6.dp),
        modifier = modifier,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = color,
                fontWeight = FontWeight.SemiBold,
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "$value%",
                    style = MaterialTheme.typography.labelSmall,
                    color = TextSecondary,
                    fontFamily = FontFamily.Monospace,
                )
                LinearProgressIndicator(
                    progress = { pct },
                    color = color,
                    trackColor = color.copy(alpha = 0.15f),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(3.dp),
                )
            }
        }
    }
}
