package com.coding.assistant.ui.theme

import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp

private fun style(size: Int, line: Int, weight: FontWeight, spacing: TextUnit = 0.sp) =
    TextStyle(fontWeight = weight, fontSize = size.sp, lineHeight = line.sp, letterSpacing = spacing)

val Typography = Typography(
    headlineLarge = style(30, 36, FontWeight.Bold, (-0.5).sp),
    headlineMedium = style(26, 32, FontWeight.Bold, (-0.4).sp),
    titleLarge = style(20, 26, FontWeight.Bold, (-0.2).sp),
    titleMedium = style(16, 22, FontWeight.SemiBold, (-0.1).sp),
    titleSmall = style(14, 20, FontWeight.SemiBold),
    bodyLarge = style(16, 24, FontWeight.Normal),
    bodyMedium = style(15, 22, FontWeight.Normal),
    bodySmall = style(13, 18, FontWeight.Normal),
    labelLarge = style(15, 20, FontWeight.SemiBold),
    labelMedium = style(12, 16, FontWeight.SemiBold, 0.2.sp),
    labelSmall = style(12, 16, FontWeight.Normal, 0.1.sp),
)

val CodeStyle = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 12.5.sp, lineHeight = 18.sp)
