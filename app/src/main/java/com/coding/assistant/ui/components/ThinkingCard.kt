package com.coding.assistant.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.coding.assistant.R
import com.coding.assistant.ui.theme.NeuralSurface
import com.coding.assistant.ui.theme.TerminalAmber
import com.coding.assistant.ui.theme.TextSecondary
import com.coding.assistant.ui.theme.TextTertiary

@Composable
fun ThinkingCard(busy: Boolean, activity: String?, details: String, modifier: Modifier = Modifier) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    AnimatedVisibility(
        visible = busy,
        enter = expandVertically() + fadeIn(),
        exit = shrinkVertically() + fadeOut(),
        modifier = modifier,
    ) {
        Surface(
            onClick = { expanded = !expanded },
            color = NeuralSurface,
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(Modifier.padding(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    PulsingDot(TerminalAmber)
                    Text(
                        activity ?: stringResource(R.string.thinking),
                        style = MaterialTheme.typography.bodySmall,
                        color = TerminalAmber,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    val rotation by animateFloatAsState(if (expanded) 180f else 0f, label = "arrow")
                    Icon(
                        Icons.Default.ExpandMore,
                        contentDescription = stringResource(if (expanded) R.string.collapse else R.string.expand),
                        tint = TextTertiary,
                        modifier = Modifier.size(18.dp).graphicsLayer { rotationZ = rotation },
                    )
                }
                AnimatedVisibility(visible = expanded && details.isNotBlank()) {
                    val scroll = rememberScrollState()
                    LaunchedEffect(scroll.maxValue) { scroll.scrollTo(scroll.maxValue) }
                    Text(
                        details,
                        style = MaterialTheme.typography.bodySmall,
                        color = TextSecondary,
                        fontFamily = FontFamily.Monospace,
                        modifier = Modifier.padding(top = 8.dp).heightIn(max = 260.dp).verticalScroll(scroll),
                    )
                }
            }
        }
    }
}
