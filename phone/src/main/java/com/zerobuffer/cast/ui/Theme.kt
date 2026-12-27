package com.zerobuffer.cast.ui

import androidx.compose.foundation.text.selection.LocalTextSelectionColors
import androidx.compose.foundation.text.selection.TextSelectionColors
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.zerobuffer.cast.R

/** Black, warm white and one red: the same three as the TV's home screen. There is no light version. */
object Ink {
    val Black = Color(0xFF000000)
    val Bone = Color(0xFFF4EEEA)
    val Soft = Color(0xFFA8A19E)
    val Faint = Color(0xFF7D7774)
    val Red = Color(0xFFF01410)
    /** The red for words: bright enough to read on black. */
    val RedText = Color(0xFFFF4B42)
    val Card = Color(0xFF161011)
    val Raised = Color(0xFF241A1B)
    val Sheet = Color(0xFF1A1213)
    val Hair = Color(0x14FFFFFF)
    val Green = Color(0xFF30D158)
    val Amber = Color(0xFFFFB020)
}

@OptIn(ExperimentalTextApi::class)
private fun outfit(weight: Int) = Font(R.font.outfit, FontWeight(weight), variationSettings = FontVariation.Settings(FontVariation.weight(weight)))
val Outfit = FontFamily(outfit(400), outfit(500), outfit(600))

private fun style(size: Int, line: Int, weight: FontWeight, spacing: Double = 0.0) =
    TextStyle(fontFamily = Outfit, fontSize = size.sp, lineHeight = line.sp, fontWeight = weight, letterSpacing = spacing.sp)

object Type {
    val Large = style(34, 40, FontWeight.SemiBold, -0.6)
    val Title = style(24, 30, FontWeight.SemiBold, -0.2)
    val Section = style(20, 26, FontWeight.SemiBold)
    val Row = style(16, 21, FontWeight.Medium)
    val Button = style(16, 20, FontWeight.SemiBold)
    val Body = style(15, 21, FontWeight.Normal)
    val Small = style(13, 18, FontWeight.Normal)
    val Tab = style(11, 14, FontWeight.Medium)
}

private val colors = darkColorScheme(
    primary = Ink.Red, onPrimary = Ink.Bone, primaryContainer = Ink.Raised, onPrimaryContainer = Ink.Bone,
    secondary = Ink.Bone, onSecondary = Ink.Black, secondaryContainer = Ink.Raised, onSecondaryContainer = Ink.Bone,
    background = Ink.Black, onBackground = Ink.Bone, surface = Ink.Black, onSurface = Ink.Bone,
    surfaceVariant = Ink.Card, onSurfaceVariant = Ink.Soft, surfaceContainer = Ink.Sheet, surfaceContainerLow = Ink.Sheet,
    surfaceContainerHigh = Ink.Sheet, surfaceContainerHighest = Ink.Raised, outline = Ink.Faint, outlineVariant = Ink.Hair, error = Ink.RedText,
)

@Composable
fun ZeroBufferTheme(content: @Composable () -> Unit) {
    val type = Typography(bodyLarge = Type.Row, bodyMedium = Type.Body, bodySmall = Type.Small, titleLarge = Type.Title, titleMedium = Type.Section, labelLarge = Type.Button)
    MaterialTheme(colorScheme = colors, typography = type) {
        CompositionLocalProvider(LocalTextSelectionColors provides TextSelectionColors(Ink.Red, Ink.Red.copy(alpha = 0.4f)), content = content)
    }
}
