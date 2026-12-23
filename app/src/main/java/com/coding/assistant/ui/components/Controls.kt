package com.coding.assistant.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.coding.assistant.ui.theme.Accent
import com.coding.assistant.ui.theme.CardShape
import com.coding.assistant.ui.theme.CardSurface
import com.coding.assistant.ui.theme.ControlShape
import com.coding.assistant.ui.theme.Line
import com.coding.assistant.ui.theme.LineStrong
import com.coding.assistant.ui.theme.Motion
import com.coding.assistant.ui.theme.OnAccent
import com.coding.assistant.ui.theme.RaisedSurface
import com.coding.assistant.ui.theme.TagShape
import com.coding.assistant.ui.theme.TextPrimary
import com.coding.assistant.ui.theme.TextSecondary
import com.coding.assistant.ui.theme.TextTertiary

@Composable
private fun Modifier.pressScale(source: MutableInteractionSource): Modifier {
    val pressed by source.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) 0.97f else 1f, Motion.settle(), label = "press")
    return graphicsLayer { scaleX = scale; scaleY = scale }
}

@Composable
fun AppButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    primary: Boolean = true,
    enabled: Boolean = true,
    icon: ImageVector? = null,
) {
    val source = remember { MutableInteractionSource() }
    val fill by animateColorAsState(
        when {
            !enabled || !primary -> RaisedSurface
            else -> Accent
        },
        Motion.quick(), label = "fill",
    )
    val ink = when {
        !enabled -> TextTertiary
        primary -> OnAccent
        else -> Accent
    }
    Row(
        modifier
            .pressScale(source)
            .heightIn(min = 48.dp)
            .clip(ControlShape)
            .background(fill)
            .border(1.dp, if (primary && enabled) Color.Transparent else LineStrong, ControlShape)
            .clickable(source, ripple(), enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
    ) {
        if (icon != null) Icon(icon, contentDescription = null, tint = ink, modifier = Modifier.size(18.dp))
        Text(text, style = MaterialTheme.typography.labelLarge, color = ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
fun IconTile(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    active: Boolean = false,
) {
    val source = remember { MutableInteractionSource() }
    val tint by animateColorAsState(if (active) Accent else TextPrimary, Motion.quick(), label = "tint")
    Box(
        modifier
            .pressScale(source)
            .size(48.dp)
            .padding(2.dp)
            .clip(ControlShape)
            .background(if (active) Accent.copy(alpha = 0.16f) else CardSurface)
            .border(1.dp, if (active) Accent.copy(alpha = 0.4f) else Line, ControlShape)
            .clickable(source, ripple(), role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { Icon(icon, contentDescription = label, tint = tint, modifier = Modifier.size(20.dp)) }
}

@Composable
fun AppCard(
    modifier: Modifier = Modifier,
    selected: Boolean = false,
    onClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val fill by animateColorAsState(
        if (selected) Accent.copy(alpha = 0.1f).compositeOver(CardSurface) else CardSurface, Motion.standard(), label = "card",
    )
    val edge by animateColorAsState(if (selected) Accent.copy(alpha = 0.45f) else Line, Motion.standard(), label = "edge")
    val border = BorderStroke(1.dp, edge)
    if (onClick == null) {
        Surface(modifier.fillMaxWidth(), CardShape, fill, border = border) { Column(content = content) }
    } else {
        Surface(onClick, modifier.fillMaxWidth(), shape = CardShape, color = fill, border = border) { Column(content = content) }
    }
}

@Composable
fun SectionLabel(text: String, modifier: Modifier = Modifier) {
    Row(
        modifier.fillMaxWidth().padding(start = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text.uppercase(), style = MaterialTheme.typography.labelMedium, letterSpacing = 1.2.sp, color = TextSecondary,
            modifier = Modifier.semantics { heading() },
        )
        HorizontalDivider(color = Line)
    }
}

@Composable
fun Section(title: String, modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        SectionLabel(title)
        AppCard(content = content)
    }
}

@Composable
fun RowDivider() = HorizontalDivider(Modifier.padding(horizontal = 16.dp), color = Line)

@Composable
fun Tag(text: String, color: Color = TextSecondary, modifier: Modifier = Modifier) {
    Text(
        text, style = MaterialTheme.typography.labelMedium, color = color, maxLines = 1,
        modifier = modifier.clip(TagShape).background(color.copy(alpha = 0.15f)).padding(horizontal = 10.dp, vertical = 4.dp),
    )
}

@Composable
fun StatusDot(color: Color, modifier: Modifier = Modifier) {
    val shown by animateColorAsState(color, Motion.standard(), label = "dot")
    Box(modifier.size(8.dp).background(shown, CircleShape))
}

@Composable
fun AppSwitch(checked: Boolean, onChange: ((Boolean) -> Unit)?, enabled: Boolean = true) {
    Switch(
        checked = checked, onCheckedChange = onChange, enabled = enabled,
        colors = SwitchDefaults.colors(
            checkedThumbColor = Color.White,
            checkedTrackColor = Accent,
            uncheckedThumbColor = TextSecondary,
            uncheckedTrackColor = RaisedSurface,
            uncheckedBorderColor = LineStrong,
        ),
    )
}

@Composable
fun <T> SegmentedControl(
    options: List<T>,
    selected: T,
    label: @Composable (T) -> String,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
) {
    BoxWithConstraints(
        modifier.fillMaxWidth().height(48.dp).clip(ControlShape).background(RaisedSurface)
            .border(1.dp, LineStrong, ControlShape).padding(4.dp),
    ) {
        val cell = maxWidth / options.size
        val shape = RoundedCornerShape(9.dp)
        val index = options.indexOf(selected).coerceAtLeast(0)
        val x by animateDpAsState(cell * index, Motion.settle(), label = "segment")
        Box(Modifier.offset { IntOffset(x.roundToPx(), 0) }.width(cell).fillMaxHeight().background(Accent, shape))
        Row(Modifier.selectableGroup()) {
            options.forEach { option ->
                val on = option == selected
                val ink by animateColorAsState(if (on) OnAccent else TextSecondary, Motion.quick(), label = "ink")
                Box(
                    Modifier.width(cell).fillMaxHeight().clip(shape)
                        .selectable(on, role = Role.RadioButton) { if (!on) onSelect(option) },
                    contentAlignment = Alignment.Center,
                ) { Text(label(option), style = MaterialTheme.typography.titleSmall, color = ink, maxLines = 1) }
            }
        }
    }
}
