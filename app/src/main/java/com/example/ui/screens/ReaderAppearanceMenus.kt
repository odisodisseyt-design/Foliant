package com.example.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.PageMode
import com.example.data.ReaderFont
import com.example.data.ReaderSettings
import com.example.data.ReaderTheme
import com.example.ui.theme.LiterataFontFamily
import com.example.ui.theme.NightBg
import com.example.ui.theme.OledBg
import com.example.ui.theme.PaperBg
import com.example.ui.theme.SepiaBg
import com.example.ui.theme.toFontFamily
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Separate focused reading settings menu: Theme & screen brightness.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ThemeSettingsSheet(
    settings: ReaderSettings,
    brightnessOverride: Float?,
    onBrightnessChange: (Float) -> Unit,
    onUpdate: ((ReaderSettings) -> ReaderSettings) -> Unit,
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp)
        ) {
            Text(
                text = "Тема и яркость",
                fontFamily = LiterataFontFamily,
                fontSize = 22.sp,
                fontWeight = FontWeight.Medium
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                ReaderTheme.entries.forEach { theme ->
                    val swatch = when (theme) {
                        ReaderTheme.PAPER -> PaperBg
                        ReaderTheme.SEPIA -> SepiaBg
                        ReaderTheme.NIGHT -> NightBg
                        ReaderTheme.OLED -> OledBg
                    }
                    val selected = settings.readerTheme == theme
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .clickable { onUpdate { it.copy(theme = theme.name) } }
                            .padding(vertical = 8.dp)
                            .testTag("reader_theme_${theme.name.lowercase()}")
                    ) {
                        Box(
                            modifier = Modifier
                                .size(48.dp)
                                .clip(CircleShape)
                                .background(swatch)
                                .border(
                                    width = if (selected) 2.5.dp else 1.dp,
                                    color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
                                    shape = CircleShape
                                )
                        )
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = theme.label,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                            color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
                        )
                    }
                }
            }

            AppearanceSliderRow(
                label = "Яркость экрана",
                valueText = "${((brightnessOverride ?: 0.7f) * 100).roundToInt()}%",
                value = brightnessOverride ?: 0.7f,
                range = 0.08f..1.0f,
                onValueChange = onBrightnessChange
            )
        }
    }
}

/**
 * Separate focused reading settings menu: Font family & font size.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FontSettingsSheet(
    settings: ReaderSettings,
    onUpdate: ((ReaderSettings) -> ReaderSettings) -> Unit,
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp)
        ) {
            Text(
                text = "Шрифт",
                fontFamily = LiterataFontFamily,
                fontSize = 22.sp,
                fontWeight = FontWeight.Medium
            )

            Surface(
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = "Пример: «Самое важное — не торопиться, а чувствовать ритм каждой фразы.»",
                    fontFamily = settings.readerFont.toFontFamily(),
                    fontSize = settings.fontSizeSp.toFloat().sp,
                    lineHeight = (settings.fontSizeSp.toFloat() * settings.lineHeightMultiplier.toFloat()).sp,
                    modifier = Modifier.padding(16.dp)
                )
            }

            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Гарнитура", style = MaterialTheme.typography.titleSmall)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    ReaderFont.entries.forEach { font ->
                        val selected = settings.readerFont == font
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainer,
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 52.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .clickable { onUpdate { it.copy(fontFamily = font.name) } }
                                .testTag("reader_font_${font.name.lowercase()}")
                        ) {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.Center,
                                modifier = Modifier.padding(vertical = 8.dp)
                            ) {
                                Text(
                                    text = "Aa",
                                    fontFamily = font.toFontFamily(),
                                    fontSize = 18.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = if (selected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface
                                )
                                Text(
                                    text = font.label.take(8),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (selected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            }

            AppearanceSliderRow(
                label = "Размер шрифта",
                valueText = "${settings.fontSizeSp} sp",
                value = settings.fontSizeSp.toFloat(),
                range = 13f..30f,
                onValueChange = { v -> onUpdate { it.copy(fontSizeSp = v.roundToInt().toLong()) } }
            )
        }
    }
}

/**
 * Separate focused reading settings menu: Line spacing, margins, alignment, and page mode.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SpacingSettingsSheet(
    settings: ReaderSettings,
    onUpdate: ((ReaderSettings) -> ReaderSettings) -> Unit,
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp)
        ) {
            Text(
                text = "Интервалы и вёрстка",
                fontFamily = LiterataFontFamily,
                fontSize = 22.sp,
                fontWeight = FontWeight.Medium
            )

            AppearanceSliderRow(
                label = "Межстрочный интервал",
                valueText = String.format(Locale.ROOT, "%.2f×", settings.lineHeightMultiplier),
                value = settings.lineHeightMultiplier.toFloat(),
                range = 1.15f..2.25f,
                onValueChange = { v ->
                    onUpdate { it.copy(lineHeightMultiplier = (v * 20).roundToInt() / 20.0) }
                }
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                listOf(1.3, 1.55, 1.8, 2.0).forEach { preset ->
                    FilterChip(
                        selected = kotlin.math.abs(settings.lineHeightMultiplier - preset) < 0.04,
                        onClick = { onUpdate { it.copy(lineHeightMultiplier = preset) } },
                        label = { Text(String.format(Locale.ROOT, "%.2f×", preset)) },
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                    )
                }
            }

            AppearanceSliderRow(
                label = "Поля страницы",
                valueText = "${settings.horizontalMarginDp} dp",
                value = settings.horizontalMarginDp.toFloat(),
                range = 8f..44f,
                onValueChange = { v -> onUpdate { it.copy(horizontalMarginDp = v.roundToInt().toLong()) } }
            )

            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Режим чтения", style = MaterialTheme.typography.titleSmall)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    PageMode.entries.forEach { mode ->
                        FilterChip(
                            selected = settings.readerPageMode == mode,
                            onClick = { onUpdate { it.copy(pageMode = mode.name) } },
                            label = { Text(mode.label) },
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .testTag("reader_pagemode_${mode.name.lowercase()}")
                        )
                    }
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text("Выравнивание по ширине", style = MaterialTheme.typography.bodyMedium)
                Switch(
                    checked = settings.justifyText,
                    onCheckedChange = { checked -> onUpdate { it.copy(justifyText = checked) } }
                )
            }
        }
    }
}

@Composable
private fun AppearanceSliderRow(
    label: String,
    valueText: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    onValueChange: (Float) -> Unit
) {
    Column {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(label, style = MaterialTheme.typography.titleSmall)
            Text(
                valueText,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary
            )
        }
        Slider(
            value = value,
            onValueChange = onValueChange,
            valueRange = range
        )
    }
}
