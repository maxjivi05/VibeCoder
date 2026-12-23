package com.coding.assistant.ui.theme

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.unit.dp

private val AccentTint = Accent.copy(alpha = 0.16f).compositeOver(CardSurface)

private val AppColors = darkColorScheme(
    primary = Accent,
    onPrimary = OnAccent,
    primaryContainer = AccentTint,
    onPrimaryContainer = Accent,
    secondary = TextSecondary,
    onSecondary = AppBackground,
    secondaryContainer = AccentTint,
    onSecondaryContainer = Accent,
    tertiary = Good,
    onTertiary = AppBackground,
    error = Danger,
    onError = AppBackground,
    background = AppBackground,
    onBackground = TextPrimary,
    surface = CardSurface,
    onSurface = TextPrimary,
    surfaceVariant = RaisedSurface,
    onSurfaceVariant = TextSecondary,
    surfaceContainerLowest = AppBackground,
    surfaceContainerLow = CardSurface,
    surfaceContainer = RaisedSurface,
    surfaceContainerHigh = RaisedSurface,
    surfaceContainerHighest = RaisedSurface,
    outline = LineStrong,
    outlineVariant = Line,
)

val CardShape = RoundedCornerShape(16.dp)
val ControlShape = RoundedCornerShape(12.dp)
val TagShape = RoundedCornerShape(99.dp)

private val AppShapes = Shapes(
    extraSmall = ControlShape,
    small = RoundedCornerShape(10.dp),
    medium = CardShape,
    large = CardShape,
    extraLarge = RoundedCornerShape(22.dp),
)

object Motion {
    private val ease = CubicBezierEasing(0.2f, 0f, 0f, 1f)

    fun <T> quick(): FiniteAnimationSpec<T> = tween(140, easing = ease)
    fun <T> standard(): FiniteAnimationSpec<T> = tween(280, easing = ease)
    fun <T> settle(): FiniteAnimationSpec<T> = spring(dampingRatio = 0.85f, stiffness = Spring.StiffnessMediumLow)
}

@Composable
fun CodingAssistantTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = AppColors, typography = Typography, shapes = AppShapes, content = content)
}
