package com.neomix.ai.glasses.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

object NeoColors {
    val BgCanvas = Color(0xFF090D16)
    val BgCard = Color(0xFF121826)
    val BgCardElevated = Color(0xFF172033)
    val BorderSubtle = Color(0xFF233044)
    val AccentCyan = Color(0xFF38BDF8)
    val AccentIndigo = Color(0xFF818CF8)
    val StatusMint = Color(0xFF34D399)
    val StatusAmber = Color(0xFFFBBF24)
    val StatusCoral = Color(0xFFFB7185)
    val TextPrimary = Color(0xFFF1F5F9)
    val TextMuted = Color(0xFF94A3B8)
}

private val NeoMixDarkColors = darkColorScheme(
    primary = NeoColors.AccentCyan,
    onPrimary = Color(0xFF052033),
    primaryContainer = Color(0xFF0F3A59),
    onPrimaryContainer = Color(0xFFE0F2FE),
    secondary = NeoColors.AccentIndigo,
    onSecondary = Color(0xFF1E1B4B),
    secondaryContainer = Color(0xFF262A56),
    onSecondaryContainer = Color(0xFFE0E7FF),
    background = NeoColors.BgCanvas,
    onBackground = NeoColors.TextPrimary,
    surface = NeoColors.BgCard,
    onSurface = NeoColors.TextPrimary,
    surfaceVariant = NeoColors.BgCardElevated,
    onSurfaceVariant = NeoColors.TextMuted,
    outline = NeoColors.BorderSubtle,
    outlineVariant = Color(0xFF1B2536),
    error = NeoColors.StatusCoral
)

@Composable
fun NeoMixTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = NeoMixDarkColors,
        content = content
    )
}
