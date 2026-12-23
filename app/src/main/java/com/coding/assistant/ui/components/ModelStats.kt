package com.coding.assistant.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import com.coding.assistant.R
import com.coding.assistant.downloader.Benchmark
import com.coding.assistant.downloader.CatalogModel
import com.coding.assistant.downloader.ModelFacts
import com.coding.assistant.downloader.Speed
import com.coding.assistant.ui.theme.Accent
import com.coding.assistant.ui.theme.Good
import com.coding.assistant.ui.theme.Line
import com.coding.assistant.ui.theme.TextPrimary
import com.coding.assistant.ui.theme.TextSecondary
import com.coding.assistant.ui.theme.TextTertiary

@Composable
fun ModelStats(model: CatalogModel, facts: ModelFacts?, speed: Speed?, modifier: Modifier = Modifier, npu: Boolean = false, limit: Int = Int.MAX_VALUE) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        val strengths = buildList {
            if (npu) add(R.string.strength_npu)
            if (facts?.madeForCode == true) add(R.string.strength_coding)
            if (model.mmprojFile != null) add(R.string.strength_images)
            if (model.mmprojFile != null && facts?.hearsAudio == true) add(R.string.strength_audio)
        }
        if (strengths.isNotEmpty()) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                strengths.forEach { Tag(stringResource(it)) }
            }
        }
        if (speed != null) SpeedLine(speed)
        if (facts != null) {
            if (facts.scores.isEmpty()) {
                Text(stringResource(R.string.scores_none), style = MaterialTheme.typography.bodySmall, color = TextTertiary)
            }
            Benchmark.entries.filter { it in facts.scores }.take(limit).forEach { ScoreRow(it, facts.scores.getValue(it)) }
        }
    }
}

@Composable
private fun SpeedLine(speed: Speed) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Icon(Icons.Default.Bolt, contentDescription = null, tint = if (speed.measured) Good else TextSecondary, modifier = Modifier.size(18.dp))
        Text(
            stringResource(if (speed.measured) R.string.speed_measured else R.string.speed_estimated, speed.tokensPerSecond),
            style = MaterialTheme.typography.bodySmall, color = TextSecondary,
        )
    }
}

@Composable
private fun ScoreRow(benchmark: Benchmark, score: Double) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(
            buildAnnotatedString {
                withStyle(SpanStyle(color = TextPrimary)) { append(stringResource(meaning(benchmark))) }
                append("  ")
                append(benchmark.title)
            },
            style = MaterialTheme.typography.bodySmall, color = TextTertiary, maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        LinearProgressIndicator(
            { (score / 100).toFloat() }, Modifier.width(56.dp).height(4.dp), color = if (benchmark.coding) Accent else TextSecondary,
            trackColor = Line, gapSize = 0.dp, drawStopIndicator = {},
        )
        Text(
            stringResource(R.string.score_percent, score), style = MaterialTheme.typography.labelMedium, color = TextPrimary,
            textAlign = TextAlign.End, modifier = Modifier.width(34.dp),
        )
    }
}

private fun meaning(benchmark: Benchmark): Int = when (benchmark) {
    Benchmark.SWE_VERIFIED -> R.string.score_bugs
    Benchmark.SWE_PRO -> R.string.score_hard_bugs
    Benchmark.TERMINAL -> R.string.score_terminal
    Benchmark.LIVE_CODE -> R.string.score_writing
    Benchmark.GPQA -> R.string.score_reasoning
    Benchmark.MMLU_PRO -> R.string.score_knowledge
    Benchmark.MMMU_PRO -> R.string.score_images
}
