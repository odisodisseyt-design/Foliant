package com.example.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.BookmarkAdd
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Psychology
import androidx.compose.material.icons.rounded.RecordVoiceOver
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.material.icons.rounded.Translate
import androidx.compose.material.icons.rounded.VolumeUp
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.AnnotationRecord
import com.example.data.ChatMessage
import com.example.data.HighlightColor
import com.example.data.PageMode
import com.example.data.ParsedBook
import com.example.data.ReaderFont
import com.example.data.ReaderSettings
import com.example.data.GEMINI_TTS_VOICES
import com.example.data.NeuralTtsProvider
import com.example.data.ReaderTheme
import com.example.data.TtsEngineMode
import com.example.data.TtsPausePreset
import com.example.data.TtsVoiceStyle
import com.example.engine.TtsUiState
import com.example.ui.state.AiStreamState
import com.example.ui.state.DictionaryCardResult
import com.example.ui.state.DictionaryLookupState
import com.example.ui.theme.LiterataFontFamily
import com.example.ui.theme.NightBg
import com.example.ui.theme.OledBg
import com.example.ui.theme.PaperBg
import com.example.ui.theme.SepiaBg
import com.example.ui.theme.highlightSwatch
import com.example.ui.theme.toFontFamily
import kotlin.math.roundToInt

// --- 1. Typography & Theme Sheet (Aa) ---

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TypographySettingsSheet(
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
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Text("Оформление книги", fontFamily = LiterataFontFamily, fontSize = 22.sp, fontWeight = FontWeight.Medium)

            // 4 Theme swatches
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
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
                            .clip(RoundedCornerShape(14.dp))
                            .clickable { onUpdate { it.copy(theme = theme.name) } }
                            .padding(vertical = 6.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(44.dp)
                                .clip(CircleShape)
                                .background(swatch)
                                .border(
                                    width = if (selected) 2.5.dp else 1.dp,
                                    color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
                                    shape = CircleShape
                                )
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            theme.label,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                            color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
                        )
                    }
                }
            }

            // Font family
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Шрифт", style = MaterialTheme.typography.titleSmall)
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ReaderFont.entries.forEach { font ->
                        val selected = settings.readerFont == font
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainer,
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .clickable { onUpdate { it.copy(fontFamily = font.name) } }
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Text(
                                    text = "Aa",
                                    fontFamily = font.toFontFamily(),
                                    fontSize = 16.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = if (selected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface
                                )
                            }
                        }
                    }
                }
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceAround) {
                    ReaderFont.entries.forEach {
                        Text(it.label.take(8), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }

            // Font size
            SliderSettingRow(
                label = "Размер шрифта",
                valueText = "${settings.fontSizeSp} sp",
                value = settings.fontSizeSp.toFloat(),
                range = 13f..30f,
                onValueChange = { v -> onUpdate { it.copy(fontSizeSp = v.roundToInt().toLong()) } }
            )

            // Line height
            SliderSettingRow(
                label = "Межстрочный интервал",
                valueText = String.format("%.2f×", settings.lineHeightMultiplier),
                value = settings.lineHeightMultiplier.toFloat(),
                range = 1.2f..2.2f,
                onValueChange = { v -> onUpdate { it.copy(lineHeightMultiplier = (v * 20).roundToInt() / 20.0) } }
            )

            // Side margins
            SliderSettingRow(
                label = "Поля страницы",
                valueText = "${settings.horizontalMarginDp} dp",
                value = settings.horizontalMarginDp.toFloat(),
                range = 8f..44f,
                onValueChange = { v -> onUpdate { it.copy(horizontalMarginDp = v.roundToInt().toLong()) } }
            )

            // Brightness
            SliderSettingRow(
                label = "Яркость экрана",
                valueText = "${((brightnessOverride ?: 0.7f) * 100).roundToInt()}%",
                value = brightnessOverride ?: 0.7f,
                range = 0.08f..1.0f,
                onValueChange = onBrightnessChange
            )

            // Page mode
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                PageMode.entries.forEach { mode ->
                    FilterChip(
                        selected = settings.readerPageMode == mode,
                        onClick = { onUpdate { it.copy(pageMode = mode.name) } },
                        label = { Text(mode.label) },
                        modifier = Modifier.weight(1f)
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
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
private fun SliderSettingRow(
    label: String,
    valueText: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    onValueChange: (Float) -> Unit
) {
    Column {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(label, style = MaterialTheme.typography.titleSmall)
            Text(valueText, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
        }
        Slider(value = value, onValueChange = onValueChange, valueRange = range)
    }
}

// --- 2. TOC / Bookmarks / Search Sheet ---

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TocAndSearchSheet(
    parsedBook: ParsedBook,
    currentChapterIndex: Int,
    bookAnnotations: List<AnnotationRecord>,
    onSearch: (String) -> List<Triple<Int, Int, String>>,
    onJump: (Int, Int) -> Unit,
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var tab by remember { mutableIntStateOf(0) }
    var searchQuery by remember { mutableStateOf("") }
    val searchResults = remember(searchQuery, tab) {
        if (tab == 2) onSearch(searchQuery) else emptyList()
    }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 560.dp)
                .padding(bottom = 16.dp)
        ) {
            TabRow(selectedTabIndex = tab) {
                Tab(selected = tab == 0, onClick = { tab = 0 }, text = { Text("Главы") })
                Tab(selected = tab == 1, onClick = { tab = 1 }, text = { Text("Закладки") })
                Tab(selected = tab == 2, onClick = { tab = 2 }, text = { Text("Поиск") })
            }

            when (tab) {
                0 -> LazyColumn(modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
                    items(parsedBook.chapters, key = { it.index }) { ch ->
                        val active = ch.index == currentChapterIndex
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onJump(ch.index, 0); onDismiss() }
                                .background(
                                    if (active) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
                                    else androidx.compose.ui.graphics.Color.Transparent
                                )
                                .padding(horizontal = 20.dp, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "${ch.index + 1}.",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.width(34.dp)
                            )
                            Text(
                                text = ch.title,
                                fontFamily = LiterataFontFamily,
                                fontSize = 15.sp,
                                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                                color = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                        }
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                    }
                }
                1 -> if (bookAnnotations.isEmpty()) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(36.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            "Для этой книги пока нет закладок и цитат.",
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                } else {
                    LazyColumn(modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
                        items(bookAnnotations, key = { it.id }) { ann ->
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        onJump(ann.chapterIndex.toInt(), ann.paragraphIndex.toInt())
                                        onDismiss()
                                    }
                                    .padding(horizontal = 20.dp, vertical = 12.dp)
                            ) {
                                Text(
                                    text = "${ann.annotationKind.label} • ${ann.chapterTitle}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = highlightSwatch(ann.highlightColor)
                                )
                                Spacer(Modifier.height(4.dp))
                                Text(
                                    text = ann.quoteText,
                                    style = MaterialTheme.typography.bodyMedium,
                                    maxLines = 3,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                        }
                    }
                }
                2 -> Column(modifier = Modifier.fillMaxWidth().padding(16.dp)) {
                    OutlinedTextField(
                        value = searchQuery,
                        onValueChange = { searchQuery = it },
                        placeholder = { Text("Поиск слова или фразы в книге…") },
                        singleLine = true,
                        leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(Modifier.height(10.dp))
                    LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(searchResults) { (chIdx, pIdx, text) ->
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = MaterialTheme.colorScheme.surfaceContainerLow,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { onJump(chIdx, pIdx); onDismiss() }
                            ) {
                                Column(modifier = Modifier.padding(12.dp)) {
                                    Text(
                                        text = "Глава ${chIdx + 1}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                    Text(
                                        text = text,
                                        style = MaterialTheme.typography.bodySmall,
                                        maxLines = 3,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

// --- 3. Selection Action Sheet (Dictionary, Translate, AI Explain, Highlight, Speak) ---

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun SelectionActionSheet(
    paragraphText: String,
    paragraphIndex: Int,
    targetLanguage: String,
    lookupState: DictionaryLookupState,
    explainState: AiStreamState,
    onLookup: (String) -> Unit,
    onExplain: (String) -> Unit,
    onSaveWord: (DictionaryCardResult) -> Unit,
    onSaveHighlight: (String, String?, HighlightColor) -> Unit,
    onSpeakWord: (String, String?) -> Unit,
    onSpeakFromHere: () -> Unit,
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var selectedFragment by remember(paragraphText) { mutableStateOf(paragraphText.take(280)) }
    var noteInput by remember { mutableStateOf("") }
    var chosenColor by remember { mutableStateOf(HighlightColor.AMBER) }
    var showHighlightEditor by remember { mutableStateOf(false) }

    val quickWords = remember(paragraphText) {
        paragraphText.split(Regex("[\\s.,!?;:«»\"()—–\\[\\]]+"))
            .map { it.trim() }
            .filter { it.length >= 4 }
            .distinctBy { it.lowercase() }
            .take(18)
    }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = "Работа с фрагментом",
                fontFamily = LiterataFontFamily,
                fontSize = 20.sp,
                fontWeight = FontWeight.Medium
            )

            // Editable selected word/phrase
            OutlinedTextField(
                value = selectedFragment,
                onValueChange = { selectedFragment = it },
                label = { Text("Слово или фраза") },
                maxLines = 4,
                shape = RoundedCornerShape(14.dp),
                trailingIcon = {
                    if (selectedFragment.isNotEmpty()) {
                        IconButton(onClick = { selectedFragment = "" }) {
                            Icon(Icons.Rounded.Close, contentDescription = "Очистить")
                        }
                    }
                },
                modifier = Modifier.fillMaxWidth()
            )

            // Quick single-tap word chips from this paragraph
            if (quickWords.isNotEmpty()) {
                Text(
                    text = "Быстрый выбор слова:",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    quickWords.forEach { word ->
                        FilterChip(
                            selected = selectedFragment.equals(word, ignoreCase = true),
                            onClick = { selectedFragment = word; onLookup(word) },
                            label = { Text(word, maxLines = 1) }
                        )
                    }
                }
            }

            // Primary action row: pure Dictionary vs separate Explain button
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = { if (selectedFragment.isNotBlank()) onLookup(selectedFragment) },
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag("selection_dictionary_button"),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Icon(Icons.Rounded.Translate, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Словарь")
                }
                OutlinedButton(
                    onClick = { if (selectedFragment.isNotBlank()) onExplain(selectedFragment) },
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag("selection_explain_button"),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Icon(Icons.Rounded.Psychology, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Объясни")
                }
            }

            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = { showHighlightEditor = !showHighlightEditor },
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Icon(Icons.Rounded.BookmarkAdd, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Цитата")
                }
                OutlinedButton(
                    onClick = { onSpeakFromHere(); onDismiss() },
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Icon(Icons.Rounded.RecordVoiceOver, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Озвучить")
                }
            }

            // Dictionary lookup result card
            when (lookupState) {
                DictionaryLookupState.Idle -> {}
                DictionaryLookupState.Loading -> Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                        Text("Подбираем точный перевод и значение…")
                    }
                }
                is DictionaryLookupState.Error -> Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.errorContainer,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        lookupState.message,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier.padding(14.dp)
                    )
                }
                is DictionaryLookupState.Success -> {
                    val card = lookupState.card
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = card.word,
                                        fontFamily = LiterataFontFamily,
                                        fontSize = 20.sp,
                                        fontWeight = FontWeight.Medium
                                    )
                                    Text(
                                        text = card.translation,
                                        style = MaterialTheme.typography.titleSmall,
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                }
                                IconButton(onClick = { onSpeakWord(card.word, card.sourceLang) }) {
                                    Icon(Icons.Rounded.VolumeUp, contentDescription = "Озвучить")
                                }
                            }
                            if (card.partOfSpeech.isNotBlank()) {
                                Text(
                                    text = "${card.partOfSpeech} • ${card.sourceLang} → $targetLanguage",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            if (card.definition.isNotBlank()) {
                                Text(card.definition, style = MaterialTheme.typography.bodyMedium)
                            }
                            if (card.synonyms.isNotBlank()) {
                                Text(
                                    "Синонимы: ${card.synonyms}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            if (card.exampleUsage.isNotBlank()) {
                                Text(
                                    "Пример: «${card.exampleUsage}»",
                                    style = MaterialTheme.typography.bodySmall.copy(fontStyle = FontStyle.Italic),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Spacer(Modifier.height(4.dp))
                            Button(
                                onClick = { onSaveWord(card) },
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text("Сохранить в словарь")
                            }
                        }
                    }
                }
            }

            // Streaming AI Explanation
            when (explainState) {
                AiStreamState.Idle -> {}
                AiStreamState.Loading -> Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.padding(8.dp)
                ) {
                    CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                    Text("ИИ готовит разбор…")
                }
                is AiStreamState.Streaming -> Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(explainState.text, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(14.dp))
                }
                is AiStreamState.Success -> Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(explainState.text, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(14.dp))
                }
                is AiStreamState.Error -> Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.errorContainer,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(explainState.message, color = MaterialTheme.colorScheme.onErrorContainer, modifier = Modifier.padding(14.dp))
                }
            }

            // Highlight & note editor
            if (showHighlightEditor) {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text("Цвет маркера", style = MaterialTheme.typography.titleSmall)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            HighlightColor.entries.forEach { hc ->
                                Box(
                                    modifier = Modifier
                                        .size(48.dp)
                                        .clip(CircleShape)
                                        .clickable { chosenColor = hc },
                                    contentAlignment = Alignment.Center
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(30.dp)
                                            .clip(CircleShape)
                                            .background(highlightSwatch(hc))
                                            .border(
                                                width = if (chosenColor == hc) 2.5.dp else 0.dp,
                                                color = if (chosenColor == hc) MaterialTheme.colorScheme.onSurface else androidx.compose.ui.graphics.Color.Transparent,
                                                shape = CircleShape
                                            )
                                    )
                                }
                            }
                        }
                        OutlinedTextField(
                            value = noteInput,
                            onValueChange = { noteInput = it },
                            label = { Text("Заметка (необязательно)") },
                            minLines = 2,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Button(
                            onClick = {
                                onSaveHighlight(
                                    selectedFragment.ifBlank { paragraphText.take(400) },
                                    noteInput.ifBlank { null },
                                    chosenColor
                                )
                                onDismiss()
                            },
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Text("Сохранить цитату (абз. ${paragraphIndex + 1})")
                        }
                    }
                }
            }
        }
    }
}

// --- 4. AI Companion Bottom Sheet ---

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AiCompanionSheet(
    bookTitle: String,
    chapterTitle: String,
    messages: List<ChatMessage>,
    streamState: AiStreamState,
    onSendPrompt: (display: String, fullPrompt: String?) -> Unit,
    onClearChat: () -> Unit,
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var input by remember { mutableStateOf("") }
    val listState = rememberLazyListState()

    LaunchedEffect(messages.size, messages.lastOrNull()?.text?.length) {
        if (messages.isNotEmpty()) {
            listState.animateScrollToItem(messages.lastIndex)
        }
    }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 380.dp, max = 600.dp)
                .padding(horizontal = 18.dp)
                .padding(bottom = 18.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Icon(Icons.Rounded.AutoAwesome, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(8.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text("ИИ-помощник", fontFamily = LiterataFontFamily, fontSize = 20.sp, fontWeight = FontWeight.Medium)
                    Text(
                        "$bookTitle • $chapterTitle",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                if (messages.isNotEmpty()) {
                    IconButton(onClick = onClearChat) {
                        Icon(Icons.Rounded.DeleteSweep, contentDescription = "Очистить чат")
                    }
                }
            }

            Spacer(Modifier.height(10.dp))

            // Spoiler-free quick action pills
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                item {
                    FilterChip(
                        selected = false,
                        onClick = {
                            onSendPrompt(
                                "Пересказ главы",
                                "Кратко и увлекательно перескажи ключевые события или идеи текущего фрагмента главы «$chapterTitle». Строго без спойлеров к будущим главам."
                            )
                        },
                        label = { Text("Пересказ главы") }
                    )
                }
                item {
                    FilterChip(
                        selected = false,
                        onClick = {
                            onSendPrompt(
                                "Персонажи и термины",
                                "Выдели и кратко объясни главных персонажей, понятия или термины, которые встречаются в текущем фрагменте главы «$chapterTitle»."
                            )
                        },
                        label = { Text("Кто это / что это?") }
                    )
                }
                item {
                    FilterChip(
                        selected = false,
                        onClick = {
                            onSendPrompt(
                                "Объяснить проще",
                                "Объясни суть текущего отрывка простым живым языком, как для друга."
                            )
                        },
                        label = { Text("Проще") }
                    )
                }
                item {
                    FilterChip(
                        selected = false,
                        onClick = {
                            onSendPrompt(
                                "Главные мысли",
                                "Сформулируй 3–5 главных мыслей или наблюдений из этого фрагмента."
                            )
                        },
                        label = { Text("Главные мысли") }
                    )
                }
            }

            Spacer(Modifier.height(10.dp))

            // Chat history
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                if (messages.isEmpty()) {
                    item {
                        Surface(
                            shape = RoundedCornerShape(16.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerLow,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = "Задайте любой вопрос по текущей главе — ИИ учитывает прочитанный фрагмент и не выдаст спойлеров наперёд.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(16.dp)
                            )
                        }
                    }
                }
                items(messages, key = { it.id }) { msg ->
                    Box(
                        modifier = Modifier.fillMaxWidth(),
                        contentAlignment = if (msg.isUser) Alignment.CenterEnd else Alignment.CenterStart
                    ) {
                        Surface(
                            shape = RoundedCornerShape(16.dp),
                            color = if (msg.isUser) MaterialTheme.colorScheme.primaryContainer
                            else MaterialTheme.colorScheme.surfaceContainerLow,
                            modifier = Modifier.fillMaxWidth(if (msg.isUser) 0.82f else 0.94f)
                        ) {
                            if (msg.isStreaming && msg.text.isEmpty()) {
                                Row(
                                    modifier = Modifier.padding(14.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                                    Text("Думаю…", style = MaterialTheme.typography.bodySmall)
                                }
                            } else {
                                Text(
                                    text = msg.text,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = if (msg.isUser) MaterialTheme.colorScheme.onPrimaryContainer
                                    else MaterialTheme.colorScheme.onSurface,
                                    modifier = Modifier.padding(14.dp)
                                )
                            }
                        }
                    }
                }
            }

            if (streamState is AiStreamState.Error) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.errorContainer,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 6.dp)
                ) {
                    Text(
                        streamState.message,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier.padding(10.dp)
                    )
                }
            }

            Spacer(Modifier.height(8.dp))

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                OutlinedTextField(
                    value = input,
                    onValueChange = { input = it },
                    placeholder = { Text("Спросить о книге…") },
                    singleLine = true,
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.weight(1f)
                )
                IconButton(
                    onClick = {
                        val text = input.trim()
                        if (text.isNotEmpty()) {
                            onSendPrompt(text, null)
                            input = ""
                        }
                    },
                    enabled = input.isNotBlank() && streamState !is AiStreamState.Loading && streamState !is AiStreamState.Streaming
                ) {
                    Icon(
                        Icons.AutoMirrored.Rounded.Send,
                        contentDescription = "Отправить",
                        tint = MaterialTheme.colorScheme.primary
                    )
                }
            }
        }
    }
}

// --- 5. Dual-Mode Russian TTS Mini-Player Bar ---

@Composable
fun TtsMiniPlayerBar(
    ttsState: TtsUiState,
    onTogglePlayPause: () -> Unit,
    onPrev: () -> Unit,
    onNext: () -> Unit,
    onSpeedChange: (Float) -> Unit,
    onPitchChange: (Float) -> Unit,
    onEngineModeChange: (TtsEngineMode) -> Unit,
    onNeuralTtsProviderChange: (NeuralTtsProvider) -> Unit = {},
    onGeminiVoiceChange: (String) -> Unit,
    onGeminiStyleChange: (TtsVoiceStyle) -> Unit,
    onPausePresetChange: (TtsPausePreset) -> Unit,
    onExpressiveChange: (Boolean) -> Unit,
    onSystemVoiceChange: (String) -> Unit,
    onLanguageChange: (String) -> Unit,
    onSleepTimer: (minutes: Int?, stopAtChapterEnd: Boolean) -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier
) {
    var expanded by remember { mutableStateOf(false) }

    Surface(
        shape = RoundedCornerShape(22.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        tonalElevation = 6.dp,
        shadowElevation = 8.dp,
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 8.dp)
    ) {
        Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                IconButton(onClick = onPrev) {
                    Icon(Icons.Rounded.SkipPrevious, contentDescription = "Предыдущий абзац")
                }
                IconButton(onClick = onTogglePlayPause) {
                    if (ttsState.buffering) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(22.dp),
                            strokeWidth = 2.dp
                        )
                    } else {
                        Icon(
                            imageVector = if (ttsState.speaking) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                            contentDescription = if (ttsState.speaking) "Пауза" else "Озвучить",
                            tint = MaterialTheme.colorScheme.primary
                        )
                    }
                }
                IconButton(onClick = onNext) {
                    Icon(Icons.Rounded.SkipNext, contentDescription = "Следующий абзац")
                }
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .clickable { expanded = !expanded }
                        .padding(horizontal = 6.dp)
                ) {
                    val engineBadge = if (ttsState.engineMode == TtsEngineMode.NEURAL_GEMINI) {
                        val p = ttsState.neuralTtsProvider
                        if (p == NeuralTtsProvider.GEMINI) {
                            "Gemini • ${ttsState.geminiVoiceName}"
                        } else {
                            val shortModel = ttsState.neuralTtsModel
                                .substringAfterLast('/')
                                .ifBlank { p.shortName }
                            "${p.shortName} • $shortModel"
                        }
                    } else {
                        "Офлайн ru"
                    }
                    Text(
                        text = String.format("%s • %.2f×", engineBadge, ttsState.speed),
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    val statusLabel = when {
                        ttsState.errorMessage != null -> ttsState.errorMessage
                        ttsState.buffering -> "Синтез живой речи…"
                        ttsState.stopAtChapterEnd -> "Стоп в конце главы"
                        ttsState.sleepRemainingSeconds != null -> "Сон: ${ttsState.sleepRemainingSeconds / 60}:${(ttsState.sleepRemainingSeconds % 60).toString().padStart(2, '0')}"
                        else -> if (expanded) "Скрыть настройки" else "Голос, паузы и таймер"
                    }
                    Text(
                        text = statusLabel,
                        style = MaterialTheme.typography.labelSmall,
                        color = if (ttsState.errorMessage != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                IconButton(onClick = { expanded = !expanded }) {
                    Icon(Icons.Rounded.Timer, contentDescription = "Настройки озвучки")
                }
                IconButton(onClick = onClose) {
                    Icon(Icons.Rounded.Close, contentDescription = "Закрыть плеер")
                }
            }

            if (ttsState.neuralFallbackSuggested) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 6.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.End
                ) {
                    FilterChip(
                        selected = false,
                        onClick = { onEngineModeChange(TtsEngineMode.SYSTEM_OFFLINE) },
                        label = { Text("Перейти на офлайн TTS") }
                    )
                }
            }

            if (expanded) {
                HorizontalDivider(modifier = Modifier.padding(vertical = 6.dp))
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 360.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text("Режим озвучки", style = MaterialTheme.typography.labelMedium)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        TtsEngineMode.entries.forEach { mode ->
                            FilterChip(
                                selected = ttsState.engineMode == mode,
                                onClick = { onEngineModeChange(mode) },
                                label = { Text(mode.label) },
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }

                    if (ttsState.engineMode == TtsEngineMode.NEURAL_GEMINI) {
                        Text("Платформа нейро-диктора", style = MaterialTheme.typography.labelMedium)
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            items(NeuralTtsProvider.entries) { provider ->
                                FilterChip(
                                    selected = ttsState.neuralTtsProvider == provider,
                                    onClick = { onNeuralTtsProviderChange(provider) },
                                    label = { Text(provider.shortName) },
                                    modifier = Modifier.heightIn(min = 48.dp)
                                )
                            }
                        }
                        if (ttsState.neuralTtsProvider == NeuralTtsProvider.GEMINI) {
                            Text("Студийный голос Gemini", style = MaterialTheme.typography.labelMedium)
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                items(GEMINI_TTS_VOICES) { voice ->
                                    FilterChip(
                                        selected = ttsState.geminiVoiceName == voice.id,
                                        onClick = { onGeminiVoiceChange(voice.id) },
                                        label = { Text("${voice.label} (${voice.hint})") }
                                    )
                                }
                            }
                            Text("Манера чтения", style = MaterialTheme.typography.labelMedium)
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                items(TtsVoiceStyle.entries) { style ->
                                    FilterChip(
                                        selected = ttsState.geminiVoiceStyle == style,
                                        onClick = { onGeminiStyleChange(style) },
                                        label = { Text(style.label) }
                                    )
                                }
                            }
                        } else {
                            val activeModelText = ttsState.neuralTtsModel.ifBlank { "не задана" }
                            val voiceSuffix = ttsState.neuralTtsVoice.takeIf { it.isNotBlank() }?.let { " • голос: $it" }.orEmpty()
                            Text(
                                text = "Модель: $activeModelText$voiceSuffix\nКлюч, модель и голос настраиваются в Профиль → «Нейро-диктор».",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    } else {
                        if (ttsState.availableSystemVoices.isNotEmpty()) {
                            Text("Русский голос на устройстве", style = MaterialTheme.typography.labelMedium)
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                items(ttsState.availableSystemVoices) { voice ->
                                    FilterChip(
                                        selected = ttsState.selectedVoiceName == voice.name,
                                        onClick = { onSystemVoiceChange(voice.name) },
                                        label = { Text(voice.displayLabel) }
                                    )
                                }
                            }
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text("Выразительная интонация (? ! …)", style = MaterialTheme.typography.bodySmall)
                            Switch(
                                checked = ttsState.expressiveIntonation,
                                onCheckedChange = onExpressiveChange
                            )
                        }
                    }

                    Text("Паузы на запятых и точках", style = MaterialTheme.typography.labelMedium)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        TtsPausePreset.entries.forEach { preset ->
                            FilterChip(
                                selected = ttsState.pausePreset == preset,
                                onClick = { onPausePresetChange(preset) },
                                label = { Text(preset.label) },
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }

                    val speedPresets = listOf(0.75f, 1.0f, 1.25f, 1.5f, 1.75f, 2.0f)
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(speedPresets) { sp ->
                            FilterChip(
                                selected = kotlin.math.abs(ttsState.speed - sp) < 0.05f,
                                onClick = { onSpeedChange(sp) },
                                label = { Text("${sp}×") }
                            )
                        }
                    }
                    SliderSettingRow(
                        label = "Точная скорость",
                        valueText = String.format("%.2f×", ttsState.speed),
                        value = ttsState.speed,
                        range = 0.5f..2.5f,
                        onValueChange = onSpeedChange
                    )
                    SliderSettingRow(
                        label = "Тембр (высота голоса)",
                        valueText = String.format("%.2f", ttsState.pitch),
                        value = ttsState.pitch,
                        range = 0.7f..1.5f,
                        onValueChange = onPitchChange
                    )
                    Text("Таймер сна", style = MaterialTheme.typography.labelMedium)
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        item {
                            FilterChip(
                                selected = ttsState.sleepTimerMinutes == null && !ttsState.stopAtChapterEnd,
                                onClick = { onSleepTimer(null, false) },
                                label = { Text("Выкл") }
                            )
                        }
                        items(listOf(15, 30, 45, 60)) { mins ->
                            FilterChip(
                                selected = ttsState.sleepTimerMinutes == mins,
                                onClick = { onSleepTimer(mins, false) },
                                label = { Text("$mins мин") }
                            )
                        }
                        item {
                            FilterChip(
                                selected = ttsState.stopAtChapterEnd,
                                onClick = { onSleepTimer(null, true) },
                                label = { Text("До конца главы") }
                            )
                        }
                    }
                    if (ttsState.engineMode == TtsEngineMode.SYSTEM_OFFLINE && ttsState.availableLanguages.size > 1) {
                        Text("Язык голоса", style = MaterialTheme.typography.labelMedium)
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            items(ttsState.availableLanguages.take(10)) { tag ->
                                FilterChip(
                                    selected = ttsState.selectedLanguageTag == tag,
                                    onClick = { onLanguageChange(tag) },
                                    label = { Text(tag) }
                                )
                            }
                        }
                    }
                    TextButton(
                        onClick = { expanded = false },
                        modifier = Modifier
                            .align(Alignment.End)
                            .heightIn(min = 48.dp)
                    ) {
                        Text("Свернуть")
                    }
                }
            }
        }
    }
}
