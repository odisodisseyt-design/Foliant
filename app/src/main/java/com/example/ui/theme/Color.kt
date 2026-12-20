package com.example.ui.theme

import androidx.compose.ui.graphics.Color
import com.example.data.HighlightColor

// Cozy Paper (Default Light)
val PaperBg = Color(0xFFFAF6F0)
val PaperSurface = Color(0xFFFFFFFF)
val PaperSurfaceVariant = Color(0xFFF1EAE0)
val PaperInk = Color(0xFF2C241E)
val PaperInkMuted = Color(0xFF6B5E52)
val PaperOutline = Color(0xFFDCD1C2)
val PaperAccent = Color(0xFF8C3B2B)      // Terracotta silk bookmark
val PaperAccentSoft = Color(0xFFF4DFDA)
val PaperSage = Color(0xFF4E6E58)        // Sage leaf secondary
val PaperSageSoft = Color(0xFFDFE9E1)

// Warm Sepia (Parchment)
val SepiaBg = Color(0xFFF1E6D0)
val SepiaSurface = Color(0xFFF7EFE0)
val SepiaSurfaceVariant = Color(0xFFE5D6BA)
val SepiaInk = Color(0xFF3B2E20)
val SepiaInkMuted = Color(0xFF6F5B44)
val SepiaOutline = Color(0xFFCBB696)
val SepiaAccent = Color(0xFF9A4526)      // Burnt sienna
val SepiaAccentSoft = Color(0xFFEED3C4)
val SepiaSage = Color(0xFF4C654F)

// Night (Soft Warm Dark)
val NightBg = Color(0xFF1B1917)
val NightSurface = Color(0xFF25221F)
val NightSurfaceVariant = Color(0xFF302C28)
val NightInk = Color(0xFFE6DDD0)
val NightInkMuted = Color(0xFFA89C8E)
val NightOutline = Color(0xFF443E38)
val NightAccent = Color(0xFFD48A6A)      // Warm terracotta glow
val NightAccentSoft = Color(0xFF3F2B23)
val NightSage = Color(0xFF88AD92)

// OLED (True Black)
val OledBg = Color(0xFF000000)
val OledSurface = Color(0xFF121212)
val OledSurfaceVariant = Color(0xFF1E1E1E)
val OledInk = Color(0xFFD5CEC2)          // Eye-safe off-white
val OledInkMuted = Color(0xFF92897E)
val OledOutline = Color(0xFF2E2A26)
val OledAccent = Color(0xFFC97B5B)
val OledAccentSoft = Color(0xFF2D1E19)
val OledSage = Color(0xFF7FA288)

fun highlightPigment(color: HighlightColor, isDark: Boolean): Color = when (color) {
    HighlightColor.AMBER -> if (isDark) Color(0x55E3A845) else Color(0x55F2C96B)
    HighlightColor.SAGE -> if (isDark) Color(0x556AA67C) else Color(0x5597C8A4)
    HighlightColor.ROSE -> if (isDark) Color(0x55D47C82) else Color(0x55EBA4AA)
    HighlightColor.SKY -> if (isDark) Color(0x55639AC2) else Color(0x558CC2EA)
}

fun highlightSwatch(color: HighlightColor): Color = when (color) {
    HighlightColor.AMBER -> Color(0xFFE2A83B)
    HighlightColor.SAGE -> Color(0xFF5D966D)
    HighlightColor.ROSE -> Color(0xFFC96F78)
    HighlightColor.SKY -> Color(0xFF5A90B8)
}

// Book cover spine palette for books without embedded cover artwork
val BookCoverPalettes: List<Pair<Color, Color>> = listOf(
    Color(0xFF7D3A2D) to Color(0xFFF6ECE2), // Terracotta cloth
    Color(0xFF3E5B4B) to Color(0xFFF1F0E8), // Deep sage linen
    Color(0xFF3B4D61) to Color(0xFFEEF1F4), // Slate indigo
    Color(0xFF6B4E37) to Color(0xFFF5EDE2), // Walnut leather
    Color(0xFF6E3B4D) to Color(0xFFF6EBEF), // Burgundy plum
    Color(0xFF5A5D3A) to Color(0xFFF4F3E8), // Olive buckram
)
