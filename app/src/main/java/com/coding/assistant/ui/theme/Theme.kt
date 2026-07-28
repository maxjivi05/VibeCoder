package com.coding.assistant.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable

private val VibeCodingColorScheme = darkColorScheme(
    primary = MatrixGreen,
    onPrimary = NeuralBackground,
    primaryContainer = MatrixGreenDim.copy(alpha = 0.15f),
    onPrimaryContainer = MatrixGreen,

    secondary = TerminalAmber,
    onSecondary = NeuralBackground,
    secondaryContainer = TerminalAmberDim.copy(alpha = 0.15f),
    onSecondaryContainer = TerminalAmber,

    tertiary = ElectricBlue,
    onTertiary = NeuralBackground,
    tertiaryContainer = ElectricBlueDim.copy(alpha = 0.15f),
    onTertiaryContainer = ElectricBlue,

    error = PulsingRed,
    onError = NeuralBackground,
    errorContainer = PulsingRedDim.copy(alpha = 0.15f),
    onErrorContainer = PulsingRed,

    background = NeuralBackground,
    onBackground = TextPrimary,
    surface = NeuralSurface,
    onSurface = TextPrimary,
    surfaceVariant = NeuralSurfaceVariant,
    onSurfaceVariant = TextSecondary,

    outline = CardBorder,
    outlineVariant = GridLine,
)

@Composable
fun CodingAssistantTheme(
    content: @Composable () -> Unit,
) {
    MaterialTheme(
        colorScheme = VibeCodingColorScheme,
        typography = Typography,
        content = content,
    )
}
