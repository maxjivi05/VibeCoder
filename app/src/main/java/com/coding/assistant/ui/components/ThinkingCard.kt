package com.coding.assistant.ui.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.coding.assistant.R
import com.coding.assistant.ui.theme.Accent
import com.coding.assistant.ui.theme.CodeStyle
import com.coding.assistant.ui.theme.Motion
import com.coding.assistant.ui.theme.TextPrimary
import com.coding.assistant.ui.theme.TextSecondary
import com.coding.assistant.ui.theme.TextTertiary

private const val NEAR_END = 60

@Composable
fun ThinkingCard(busy: Boolean, activity: String, progress: String, details: String, compact: Boolean, modifier: Modifier = Modifier) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    AnimatedVisibility(
        visible = busy,
        enter = expandVertically(Motion.standard()) + fadeIn(Motion.standard()),
        exit = shrinkVertically(Motion.standard()) + fadeOut(Motion.quick()),
        modifier = modifier,
    ) {
        AppCard(onClick = { expanded = !expanded }) {
            Column(Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    PulsingDot(Accent)
                    AnimatedContent(
                        activity, Modifier.weight(1f), label = "activity",
                        transitionSpec = { fadeIn(Motion.standard()) togetherWith fadeOut(Motion.quick()) },
                    ) { shown ->
                        Text(
                            shown, style = MaterialTheme.typography.titleSmall, color = TextPrimary,
                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                    }
                    if (progress.isNotEmpty()) {
                        Text(
                            progress, Modifier.weight(1f, fill = false), style = MaterialTheme.typography.labelMedium, color = TextTertiary,
                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                    }
                    val rotation by animateFloatAsState(if (expanded) 180f else 0f, label = "arrow")
                    Icon(
                        Icons.Default.ExpandMore,
                        contentDescription = stringResource(if (expanded) R.string.collapse else R.string.expand),
                        tint = TextTertiary,
                        modifier = Modifier.size(18.dp).graphicsLayer { rotationZ = rotation },
                    )
                }
                AnimatedVisibility(visible = expanded && !compact && details.isNotBlank()) {
                    val scroll = rememberScrollState()
                    var end by remember { mutableIntStateOf(0) }
                    LaunchedEffect(scroll.maxValue) {
                        if (scroll.value >= end - NEAR_END) scroll.scrollTo(scroll.maxValue)
                        end = scroll.maxValue
                    }
                    Text(
                        details,
                        style = CodeStyle,
                        color = TextSecondary,
                        modifier = Modifier.padding(top = 8.dp).heightIn(max = 260.dp).verticalScroll(scroll),
                    )
                }
            }
        }
    }
}
