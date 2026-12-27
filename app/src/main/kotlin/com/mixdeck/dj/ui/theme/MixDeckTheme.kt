package com.mixdeck.dj.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

object MixDeckColors {
    val Background = Color(0xFF0B0D12)
    val Surface = Color(0xFF151922)
    val SurfaceElevated = Color(0xFF1E2433)
    val SurfacePressed = Color(0xFF283044)
    val Divider = Color(0xFF242B3A)
    val TextPrimary = Color(0xFFF2F5FA)
    val TextSecondary = Color(0xFF8C97AE)
    val TextMuted = Color(0xFF5A657B)

    val DeckA = Color(0xFF00E5FF)
    val DeckADim = Color(0xFF004F59)
    val DeckB = Color(0xFFFF9100)
    val DeckBDim = Color(0xFF5C3400)

    val SyncGreen = Color(0xFF00E676)
    val KillRed = Color(0xFFFF3B5C)
    val AmberWarn = Color(0xFFFFC107)

    // Frequency waveform bands
    val WaveBass = Color(0xFFFF4D4D)
    val WaveBassAlt = Color(0xFFFF9100)
    val WaveMid = Color(0xFF00E676)
    val WaveMidAlt = Color(0xFF00E5FF)
    val WaveHigh = Color(0xFFE3F2FD)

    // Stem accents
    val StemVocals = Color(0xFFFF4081)
    val StemDrums = Color(0xFFFF9100)
    val StemBass = Color(0xFF7C4DFF)
    val StemOther = Color(0xFF00E5FF)
}

private val MixDeckDarkScheme = darkColorScheme(
    primary = MixDeckColors.DeckA,
    onPrimary = Color.Black,
    secondary = MixDeckColors.DeckB,
    onSecondary = Color.Black,
    tertiary = MixDeckColors.SyncGreen,
    background = MixDeckColors.Background,
    onBackground = MixDeckColors.TextPrimary,
    surface = MixDeckColors.Surface,
    onSurface = MixDeckColors.TextPrimary,
    surfaceVariant = MixDeckColors.SurfaceElevated,
    onSurfaceVariant = MixDeckColors.TextSecondary,
    error = MixDeckColors.KillRed,
    outline = MixDeckColors.Divider,
)

private val MixDeckTypography = Typography(
    titleMedium = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.Bold, color = MixDeckColors.TextPrimary),
    titleSmall = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = MixDeckColors.TextPrimary),
    bodyMedium = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.Normal, color = MixDeckColors.TextPrimary),
    bodySmall = TextStyle(fontSize = 11.sp, fontWeight = FontWeight.Normal, color = MixDeckColors.TextSecondary),
    labelLarge = TextStyle(fontSize = 11.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace),
    labelMedium = TextStyle(fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 0.5.sp),
    labelSmall = TextStyle(fontSize = 9.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.4.sp),
)

@Composable
fun MixDeckTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = MixDeckDarkScheme,
        typography = MixDeckTypography,
        content = content,
    )
}
