package com.nexusai.server.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color

// Carbon-Titanium & Signal-Phosphor Workstation Palette
// (Preserves exported symbol names for drop-in compatibility across all screens)
val GeminiBlue = Color(0xFF38BDF8)      // Host Node / Telemetry Cyan
val GeminiViolet = Color(0xFF00E5A8)    // Partner Node / Signal Emerald
val GeminiRose = Color(0xFFF59E0B)      // Thermal / Compute Amber
val GeminiCyan = Color(0xFF22D3EE)      // Active Link Accent

val GeminiSparkleBrush = Brush.linearGradient(
    colors = listOf(Color(0xFF00E5A8), Color(0xFF38BDF8))
)

val GeminiPillBorderBrush = Brush.horizontalGradient(
    colors = listOf(
        Color(0xFF00E5A8).copy(alpha = 0.60f),
        Color(0xFF38BDF8).copy(alpha = 0.55f),
        Color(0xFF1E293B)
    )
)

private val NexusWorkstationScheme = darkColorScheme(
    primary = Color(0xFF38BDF8),
    onPrimary = Color(0xFF041E2E),
    primaryContainer = Color(0xFF0F2537),
    onPrimaryContainer = Color(0xFFBAE6FD),
    secondary = Color(0xFF00E5A8),
    onSecondary = Color(0xFF00291D),
    secondaryContainer = Color(0xFF0B2E26),
    onSecondaryContainer = Color(0xFFA7F3D0),
    tertiary = Color(0xFFF59E0B),
    background = Color(0xFF080A0D),
    surface = Color(0xFF10141B),
    surfaceVariant = Color(0xFF181E28),
    onBackground = Color(0xFFF1F5F9),
    onSurface = Color(0xFFE2E8F0),
    onSurfaceVariant = Color(0xFF8B98A9),
    outline = Color(0xFF263040),
    error = Color(0xFFF87171)
)

private val NexusPureBlackScheme = darkColorScheme(
    primary = Color(0xFF38BDF8),
    onPrimary = Color(0xFF041E2E),
    primaryContainer = Color(0xFF0C1D2B),
    onPrimaryContainer = Color(0xFFBAE6FD),
    secondary = Color(0xFF00E5A8),
    onSecondary = Color(0xFF00291D),
    secondaryContainer = Color(0xFF08241D),
    onSecondaryContainer = Color(0xFFA7F3D0),
    tertiary = Color(0xFFF59E0B),
    background = Color(0xFF000000),
    surface = Color(0xFF080A0E),
    surfaceVariant = Color(0xFF12161F),
    onBackground = Color(0xFFF8FAFC),
    onSurface = Color(0xFFE2E8F0),
    onSurfaceVariant = Color(0xFF8B98A9),
    outline = Color(0xFF1F2733),
    error = Color(0xFFF87171)
)

@Composable
fun NexusAiTheme(
    oledPureBlack: Boolean = false,
    content: @Composable () -> Unit
) {
    MaterialTheme(
        colorScheme = if (oledPureBlack) NexusPureBlackScheme else NexusWorkstationScheme,
        content = content
    )
}
