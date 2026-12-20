package com.example.ui.theme

import android.app.Activity
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import com.example.data.ReaderTheme

private val PaperColorScheme = lightColorScheme(
    primary = PaperAccent,
    onPrimary = Color.White,
    primaryContainer = PaperAccentSoft,
    onPrimaryContainer = PaperInk,
    secondary = PaperSage,
    onSecondary = Color.White,
    secondaryContainer = PaperSageSoft,
    onSecondaryContainer = PaperInk,
    background = PaperBg,
    onBackground = PaperInk,
    surface = PaperBg,
    onSurface = PaperInk,
    surfaceVariant = PaperSurfaceVariant,
    onSurfaceVariant = PaperInkMuted,
    surfaceContainerLowest = PaperSurface,
    surfaceContainerLow = Color(0xFFF6F1E9),
    surfaceContainer = PaperSurfaceVariant,
    surfaceContainerHigh = Color(0xFFEBE2D5),
    surfaceContainerHighest = Color(0xFFE3D8C8),
    outline = PaperOutline,
    outlineVariant = Color(0xFFE8DFD2)
)

private val SepiaColorScheme = lightColorScheme(
    primary = SepiaAccent,
    onPrimary = Color(0xFFFFF8F2),
    primaryContainer = SepiaAccentSoft,
    onPrimaryContainer = SepiaInk,
    secondary = SepiaSage,
    onSecondary = Color(0xFFF7F4EC),
    secondaryContainer = Color(0xFFD9E1D2),
    onSecondaryContainer = SepiaInk,
    background = SepiaBg,
    onBackground = SepiaInk,
    surface = SepiaBg,
    onSurface = SepiaInk,
    surfaceVariant = SepiaSurfaceVariant,
    onSurfaceVariant = SepiaInkMuted,
    surfaceContainerLowest = SepiaSurface,
    surfaceContainerLow = Color(0xFFEDE0C8),
    surfaceContainer = SepiaSurfaceVariant,
    surfaceContainerHigh = Color(0xFFDECEA9),
    surfaceContainerHighest = Color(0xFFD6C49D),
    outline = SepiaOutline,
    outlineVariant = Color(0xFFDCCAA9)
)

private val NightColorScheme = darkColorScheme(
    primary = NightAccent,
    onPrimary = Color(0xFF1F1612),
    primaryContainer = NightAccentSoft,
    onPrimaryContainer = NightInk,
    secondary = NightSage,
    onSecondary = Color(0xFF142117),
    secondaryContainer = Color(0xFF28362B),
    onSecondaryContainer = NightInk,
    background = NightBg,
    onBackground = NightInk,
    surface = NightBg,
    onSurface = NightInk,
    surfaceVariant = NightSurfaceVariant,
    onSurfaceVariant = NightInkMuted,
    surfaceContainerLowest = Color(0xFF141210),
    surfaceContainerLow = NightSurface,
    surfaceContainer = NightSurfaceVariant,
    surfaceContainerHigh = Color(0xFF3A3530),
    surfaceContainerHighest = Color(0xFF453F3A),
    outline = NightOutline,
    outlineVariant = Color(0xFF35302B)
)

private val OledColorScheme = darkColorScheme(
    primary = OledAccent,
    onPrimary = Color(0xFF160E0B),
    primaryContainer = OledAccentSoft,
    onPrimaryContainer = OledInk,
    secondary = OledSage,
    onSecondary = Color(0xFF0E1711),
    secondaryContainer = Color(0xFF1C2920),
    onSecondaryContainer = OledInk,
    background = OledBg,
    onBackground = OledInk,
    surface = OledBg,
    onSurface = OledInk,
    surfaceVariant = OledSurfaceVariant,
    onSurfaceVariant = OledInkMuted,
    surfaceContainerLowest = Color(0xFF000000),
    surfaceContainerLow = OledSurface,
    surfaceContainer = OledSurfaceVariant,
    surfaceContainerHigh = Color(0xFF242424),
    surfaceContainerHighest = Color(0xFF2E2E2E),
    outline = OledOutline,
    outlineVariant = Color(0xFF22201E)
)

val FoliantShapes = Shapes(
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(24.dp),
    extraLarge = RoundedCornerShape(28.dp)
)

fun ReaderTheme.colorScheme(): ColorScheme = when (this) {
    ReaderTheme.PAPER -> PaperColorScheme
    ReaderTheme.SEPIA -> SepiaColorScheme
    ReaderTheme.NIGHT -> NightColorScheme
    ReaderTheme.OLED -> OledColorScheme
}

fun ReaderTheme.isDarkTheme(): Boolean = this == ReaderTheme.NIGHT || this == ReaderTheme.OLED

@Composable
fun FoliantTheme(
    readerTheme: ReaderTheme = ReaderTheme.PAPER,
    content: @Composable () -> Unit
) {
    val scheme = readerTheme.colorScheme()
    val dark = readerTheme.isDarkTheme()
    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as? Activity)?.window ?: return@SideEffect
            val insetsController = WindowCompat.getInsetsController(window, view)
            insetsController.isAppearanceLightStatusBars = !dark
            insetsController.isAppearanceLightNavigationBars = !dark
        }
    }

    MaterialTheme(
        colorScheme = scheme,
        typography = AppTypography,
        shapes = FoliantShapes,
        content = content
    )
}
