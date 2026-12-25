package com.coding.assistant.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.coding.assistant.R
import com.coding.assistant.monitor.ResourceMonitor
import com.coding.assistant.ui.theme.Accent
import com.coding.assistant.ui.theme.Danger
import com.coding.assistant.ui.theme.Line
import com.coding.assistant.ui.theme.Motion
import com.coding.assistant.ui.theme.TextTertiary
import com.coding.assistant.ui.theme.Warning

@Composable
fun StatusStrip(
    utilization: Float,
    isCompressing: Boolean,
    contextWindow: Int,
    usage: ResourceMonitor.Usage,
    onNpu: Boolean,
    tokensPerSecond: Float,
    modifier: Modifier = Modifier,
) {
    val fraction by animateFloatAsState(utilization.coerceIn(0f, 1f), Motion.standard(), label = "context")
    val color by animateColorAsState(
        when {
            utilization < 0.6f -> Accent
            utilization < 0.85f -> Warning
            else -> Danger
        },
        Motion.standard(), label = "contextColor",
    )
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        val bar = Modifier.fillMaxWidth().height(3.dp)
        if (isCompressing) LinearProgressIndicator(bar, color = Accent, trackColor = Line)
        else LinearProgressIndicator({ if (contextWindow > 0) fraction else 0f }, bar, color = color, trackColor = Line, gapSize = 0.dp, drawStopIndicator = {})
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(
                if (isCompressing) stringResource(R.string.compressing)
                else if (contextWindow <= 0) ""
                else stringResource(R.string.context_usage, (utilization * 100).toInt(), shortTokens(contextWindow)),
                style = MaterialTheme.typography.labelSmall, color = TextTertiary, maxLines = 1,
                overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
            )
            val parts = buildList {
                if (tokensPerSecond > 0f) add(stringResource(R.string.tokens_per_second, tokensPerSecond))
                if (onNpu) add(stringResource(R.string.npu))
                add(stringResource(R.string.usage_cpu, usage.cpu))
                usage.gpu?.let { add(stringResource(R.string.usage_gpu, it)) }
                add(stringResource(R.string.usage_ram, usage.ram))
            }
            Text(parts.joinToString("  "), style = MaterialTheme.typography.labelSmall, color = TextTertiary, maxLines = 1)
        }
    }
}
