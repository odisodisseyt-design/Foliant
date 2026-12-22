package com.example.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.MenuBook
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.example.data.AiCompanionService
import com.example.data.BookCompanionData
import com.example.data.BookNarratorProfile
import com.example.data.BookRecord
import com.example.data.GeminiSettingsStore
import com.example.data.NarrationCastMode
import com.example.data.NeuralTtsProvider
import com.example.data.ParsedBook
import com.example.data.QWEN_MODEL_BASE_1_7B
import com.example.data.TtsEngineMode
import com.example.data.VoiceProfileInfo
import com.example.engine.AudiobookPlaybackService
import com.example.engine.BookAudioProgress
import com.example.engine.BookParsers
import com.example.engine.BookStorage
import com.example.engine.ChapterAudioManager
import com.example.engine.ChapterAudioStatus
import com.example.engine.TtsController
import com.example.ui.theme.LiterataFontFamily
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale

/**
 * Dedicated sheet for choosing voice operator/model and generating chapter-by-chapter
 * audiobook audio. Ready chapters become playable immediately while subsequent chapters
 * continue synthesizing. Works both on a book card in LibraryScreen and inside ReaderScreen.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChapterAudioSheet(
    book: BookRecord,
    initialChapterIndex: Int,
    geminiSettingsStore: GeminiSettingsStore,
    companionService: AiCompanionService,
    chapterAudioManager: ChapterAudioManager,
    ttsController: TtsController,
    bookStorage: BookStorage,
    parsedBookPreloaded: ParsedBook? = null,
    companionData: BookCompanionData? = null,
    onShowMessage: (String) -> Unit,
    onOpenBookAtChapter: ((Int) -> Unit)? = null,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val ttsSettings by geminiSettingsStore.ttsSettings.collectAsState()
    val ttsState by ttsController.state.collectAsState()
    val progressMap by chapterAudioManager.progressMap.collectAsState()
    val castMap by chapterAudioManager.castMap.collectAsState()
    val narratorProfileMap by chapterAudioManager.narratorProfileMap.collectAsState()
    val chapterSegmentsMap by chapterAudioManager.chapterSegmentsMap.collectAsState()
    val regeneratingSegmentKey by chapterAudioManager.regeneratingSegmentKey.collectAsState()
    val playingSegmentKey by chapterAudioManager.playingSegmentKey.collectAsState()
    val previewingRoleId by chapterAudioManager.previewingRoleId.collectAsState()
    val playbackState by AudiobookPlaybackService.playbackState.collectAsState()

    var parsedBook by remember(book.id, parsedBookPreloaded) { mutableStateOf(parsedBookPreloaded) }
    var parseError by remember(book.id) { mutableStateOf<String?>(null) }
    var startChapter by remember(book.id, initialChapterIndex) { mutableIntStateOf(initialChapterIndex.coerceAtLeast(0)) }
    var chapterDropdownOpen by remember { mutableStateOf(false) }
    var showOperatorSettings by remember { mutableStateOf(false) }
    var castMode by remember(book.id) { mutableStateOf(NarrationCastMode.SINGLE_VOICE) }
    var designerInitialProfile by remember { mutableStateOf<VoiceProfileInfo?>(null) }
    var showVoiceDesigner by remember { mutableStateOf(false) }
    var expandedSegmentsChapter by remember(book.id) { mutableStateOf<Int?>(null) }
    var narratorRefreshKey by remember { mutableIntStateOf(0) }

    val notifPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { /* Playback works regardless; permission only controls notification visibility on Android 13+. */ }

    fun ensureNotificationPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                notifPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    LaunchedEffect(book.id, parsedBookPreloaded) {
        if (parsedBookPreloaded != null) {
            parsedBook = parsedBookPreloaded
            return@LaunchedEffect
        }
        val file = bookStorage.getBookFile(book.localFileName)
        if (file == null) {
            parseError = "Файл книги не найден на устройстве."
            return@LaunchedEffect
        }
        runCatching {
            withContext(Dispatchers.IO) {
                BookParsers.parseFile(file, book.bookFormat, book.title)
            }
        }.onSuccess { parsed ->
            parsedBook = parsed
            startChapter = startChapter.coerceIn(0, (parsed.chapters.size - 1).coerceAtLeast(0))
        }.onFailure { err ->
            parseError = err.localizedMessage ?: "Не удалось прочитать главы книги."
        }
    }

    LaunchedEffect(
        parsedBook,
        ttsSettings.neuralTtsProvider,
        ttsSettings.neuralTtsModel,
        ttsSettings.neuralTtsVoice,
        ttsSettings.geminiVoiceName,
        ttsSettings.geminiVoiceStyle,
        companionData?.displayMode
    ) {
        val parsed = parsedBook ?: return@LaunchedEffect
        if (!parsed.isPdf) {
            chapterAudioManager.inspectBookChapters(book.id, parsed, companionData)
        }
    }

    val bookProgress: BookAudioProgress? = progressMap[book.id]
    val activeProvider = ttsSettings.neuralTtsProvider
    val activeModel = ttsSettings.neuralTtsModel.ifBlank { activeProvider.defaultModel }
    val isReadyProvider = geminiSettingsStore.isNeuralTtsProviderConfigured(activeProvider)

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Icon(
                    Icons.Rounded.Headphones,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(24.dp)
                )
                Spacer(Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Озвучка книги",
                        fontFamily = LiterataFontFamily,
                        fontSize = 21.sp,
                        fontWeight = FontWeight.Medium
                    )
                    Text(
                        text = book.title,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                if (onOpenBookAtChapter != null) {
                    TextButton(
                        onClick = {
                            onOpenBookAtChapter(startChapter)
                            onDismiss()
                        },
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Icon(Icons.Rounded.MenuBook, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Читать")
                    }
                }
            }

            // Engine mode toggle
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                TtsEngineMode.entries.forEach { mode ->
                    FilterChip(
                        selected = ttsState.engineMode == mode,
                        onClick = { ttsController.setEngineMode(mode) },
                        label = { Text(mode.label) },
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .testTag("sheet_tts_mode_${mode.name.lowercase()}")
                    )
                }
            }

            // Operator & model quick selector
            Text("Оператор озвучки", style = MaterialTheme.typography.labelMedium)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                NeuralTtsProvider.entries.forEach { provider ->
                    val selected = activeProvider == provider
                    val configured = geminiSettingsStore.isNeuralTtsProviderConfigured(provider)
                    FilterChip(
                        selected = selected,
                        onClick = { ttsController.setNeuralTtsProvider(provider) },
                        label = { Text(provider.shortName) },
                        leadingIcon = if (configured) {
                            {
                                Icon(
                                    Icons.Rounded.CheckCircle,
                                    contentDescription = "Настроен",
                                    tint = if (selected) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.secondary,
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                        } else null,
                        modifier = Modifier.heightIn(min = 48.dp)
                    )
                }
            }

            Surface(
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .clickable { showOperatorSettings = !showOperatorSettings }
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        Icons.Rounded.Tune,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(20.dp)
                    )
                    Spacer(Modifier.width(10.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "${activeProvider.shortName} · ${activeModel.ifBlank { "выберите модель" }}",
                            style = MaterialTheme.typography.labelLarge,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = if (isReadyProvider) {
                                "Ключ и модель готовы · нажмите, чтобы изменить"
                            } else {
                                "Нужен ключ или адрес сервера · нажмите, чтобы настроить"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = if (isReadyProvider) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.error
                        )
                    }
                    Icon(
                        imageVector = if (showOperatorSettings) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                        contentDescription = if (showOperatorSettings) "Скрыть настройки оператора" else "Открыть настройки оператора"
                    )
                }
            }

            AnimatedVisibility(visible = showOperatorSettings) {
                NeuralTtsSettingsCard(
                    geminiSettingsStore = geminiSettingsStore,
                    companionService = companionService,
                    onShowMessage = onShowMessage
                )
            }

            if (activeProvider == NeuralTtsProvider.CUSTOM && !showOperatorSettings) {
                PcServerControlCard(
                    qwenClient = chapterAudioManager.qwenServerClient,
                    customBaseUrl = ttsSettings.neuralTtsCustomBaseUrl,
                    preferredModelId = narratorProfileMap[book.id]?.preferredBaseModel?.ifBlank { QWEN_MODEL_BASE_1_7B }
                        ?: QWEN_MODEL_BASE_1_7B,
                    onShowMessage = onShowMessage
                )
            }

            AnimatedVisibility(visible = playbackState.active) {
                AudiobookMiniPlayerBar(
                    playbackState = playbackState,
                    defaultExpanded = true
                )
            }

            HorizontalDivider()

            val parsed = parsedBook
            when {
                parseError != null -> {
                    Text(
                        text = parseError.orEmpty(),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error
                    )
                }
                parsed == null -> {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.padding(vertical = 8.dp)
                    ) {
                        CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                        Text("Читаем список глав…", style = MaterialTheme.typography.bodyMedium)
                    }
                }
                parsed.isPdf -> {
                    Text(
                        text = "Поглавная нейро-озвучка доступна для EPUB, FB2, TXT и Markdown.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                else -> {
                    // Chapter start picker
                    val chapters = parsed.chapters
                    val safeStart = startChapter.coerceIn(0, (chapters.size - 1).coerceAtLeast(0))
                    val startLabel = chapters.getOrNull(safeStart)?.let {
                        "Гл. ${safeStart + 1}: ${it.title.ifBlank { "Без названия" }}"
                    } ?: "Глава 1"

                    Text("С какой главы озвучивать", style = MaterialTheme.typography.labelMedium)
                    Box(modifier = Modifier.fillMaxWidth()) {
                        OutlinedButton(
                            onClick = { chapterDropdownOpen = true },
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .testTag("chapter_audio_start_picker")
                        ) {
                            Text(
                                text = startLabel,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            Icon(Icons.Rounded.ExpandMore, contentDescription = "Выбрать главу")
                        }
                        DropdownMenu(
                            expanded = chapterDropdownOpen,
                            onDismissRequest = { chapterDropdownOpen = false }
                        ) {
                            chapters.forEachIndexed { idx, ch ->
                                DropdownMenuItem(
                                    text = {
                                        Text(
                                            "Гл. ${idx + 1}: ${ch.title.ifBlank { "Без названия" }}",
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    },
                                    onClick = {
                                        startChapter = idx
                                        chapterDropdownOpen = false
                                    }
                                )
                            }
                        }
                    }

                    // Narration mode: Single narrator vs Experimental multi-voice cast
                    Text("Режим озвучки", style = MaterialTheme.typography.labelMedium)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        NarrationCastMode.entries.forEach { mode ->
                            FilterChip(
                                selected = castMode == mode,
                                onClick = { castMode = mode },
                                label = { Text(mode.label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp)
                                    .testTag("cast_mode_chip_${mode.name.lowercase()}")
                            )
                        }
                    }

                    AnimatedVisibility(visible = castMode == NarrationCastMode.SINGLE_VOICE) {
                        androidx.compose.runtime.key(narratorRefreshKey) {
                            BookNarratorSection(
                                provider = activeProvider,
                                narratorProfile = narratorProfileMap[book.id],
                                globalDefaultVoice = if (activeProvider == NeuralTtsProvider.GEMINI) {
                                    ttsSettings.geminiVoiceName
                                } else {
                                    ttsSettings.neuralTtsVoice
                                },
                                qwenClient = chapterAudioManager.qwenServerClient,
                                customBaseUrl = ttsSettings.neuralTtsCustomBaseUrl,
                                onSaveProfile = { profile ->
                                    chapterAudioManager.saveNarratorProfile(book.id, profile)
                                },
                                onOpenDesigner = { profile ->
                                    designerInitialProfile = profile
                                    showVoiceDesigner = true
                                },
                                onPlaySample = { audio ->
                                    chapterAudioManager.playSampleBytes(audio.pcmBytes, audio.sampleRate, audio.container)
                                },
                                onShowMessage = onShowMessage
                            )
                        }
                    }

                    AnimatedVisibility(visible = castMode == NarrationCastMode.MULTI_VOICE) {
                        MultiVoiceCastEditor(
                            cast = castMap[book.id],
                            activeChapterIndex = safeStart,
                            provider = activeProvider,
                            isAnalyzing = bookProgress?.analyzingCast == true,
                            previewingRoleId = previewingRoleId,
                            onAnalyzeChapter = {
                                chapterAudioManager.analyzeCastForChapter(
                                    book = book,
                                    parsedBook = parsed,
                                    chapterIndex = safeStart,
                                    companionData = companionData,
                                    onComplete = { res ->
                                        res.onFailure { err ->
                                            onShowMessage(err.localizedMessage ?: "Не удалось подобрать роли.")
                                        }
                                    }
                                )
                            },
                            onUpdateRole = { roleId, voiceId, styleInstruction ->
                                chapterAudioManager.updateRole(book.id, roleId, voiceId, styleInstruction)
                            },
                            onMergeRole = { src, target ->
                                chapterAudioManager.mergeRoleInto(book.id, src, target)
                            },
                            onPreviewRole = { role ->
                                if (!isReadyProvider) {
                                    showOperatorSettings = true
                                    onShowMessage("Сначала настройте ключ или сервер ${activeProvider.shortName}.")
                                    return@MultiVoiceCastEditor
                                }
                                chapterAudioManager.previewRoleVoice(role) { err ->
                                    onShowMessage(err)
                                }
                            }
                        )
                    }

                    // Main action buttons
                    val isRunning = bookProgress?.running == true
                    val isAnalyzing = bookProgress?.analyzingCast == true
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        if (isRunning || isAnalyzing) {
                            OutlinedButton(
                                onClick = { chapterAudioManager.stopGenerating(book.id) },
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp)
                                    .testTag("chapter_audio_stop_button")
                            ) {
                                Icon(Icons.Rounded.Stop, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Остановить")
                            }
                        } else {
                            Button(
                                onClick = {
                                    if (!isReadyProvider) {
                                        showOperatorSettings = true
                                        onShowMessage("Сначала укажите ключ или адрес для ${activeProvider.shortName}.")
                                        return@Button
                                    }
                                    chapterAudioManager.startGenerating(
                                        book = book,
                                        parsedBook = parsed,
                                        startChapterIndex = safeStart,
                                        companionData = companionData,
                                        castMode = castMode
                                    )
                                },
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp)
                                    .testTag("chapter_audio_generate_button")
                            ) {
                                Icon(Icons.Rounded.GraphicEq, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    if (castMode == NarrationCastMode.MULTI_VOICE) "Озвучить по ролям" else "Озвучить по главам",
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }

                        OutlinedButton(
                            onClick = {
                                ensureNotificationPermission()
                                chapterAudioManager.playChapterNow(
                                    book = book,
                                    parsedBook = parsed,
                                    chapterIndex = safeStart,
                                    companionData = companionData,
                                    ttsController = ttsController
                                )
                                onOpenBookAtChapter?.invoke(safeStart)
                                onDismiss()
                            },
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("chapter_audio_listen_button")
                        ) {
                            Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Слушать")
                        }
                    }

                    // Live generation status banner
                    val bp = bookProgress
                    if (bp != null && (bp.statusText.isNotBlank() || bp.errorMessage != null)) {
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = if (bp.errorMessage != null) {
                                MaterialTheme.colorScheme.errorContainer
                            } else {
                                MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Text(
                                    text = bp.errorMessage ?: bp.statusText,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (bp.errorMessage != null) {
                                        MaterialTheme.colorScheme.onErrorContainer
                                    } else {
                                        MaterialTheme.colorScheme.onPrimaryContainer
                                    }
                                )
                                if (bp.running) {
                                    val activeCh = bp.chapters.getOrNull(bp.activeChapterIndex)
                                    val frac = if (activeCh != null && activeCh.totalParagraphs > 0) {
                                        activeCh.doneParagraphs.toFloat() / activeCh.totalParagraphs.toFloat()
                                    } else 0f
                                    LinearProgressIndicator(
                                        progress = { frac.coerceIn(0f, 1f) },
                                        modifier = Modifier.fillMaxWidth().height(5.dp)
                                    )
                                }
                            }
                        }
                    }

                    // Chapter list with persistent size, instant Play, Share Export, and Delete
                    val chapterStates = bp?.chapters
                    val totalBookBytes = bp?.bookAudioBytes ?: 0L
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Главы (${chapters.size})",
                                style = MaterialTheme.typography.titleSmall
                            )
                            if (totalBookBytes > 0L) {
                                Text(
                                    text = "Папка книги: ${formatAudioSize(totalBookBytes)}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.secondary
                                )
                            }
                        }
                        if (totalBookBytes > 0L && !isRunning) {
                            TextButton(
                                onClick = {
                                    chapterAudioManager.deleteBookAudio(book.id)
                                    onShowMessage("Аудиофайлы этой книги удалены.")
                                },
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("delete_book_audio_button")
                            ) {
                                Icon(Icons.Rounded.DeleteOutline, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Очистить")
                            }
                        }
                    }

                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        chapters.forEachIndexed { idx, ch ->
                            val st = chapterStates?.getOrNull(idx)
                            val status = st?.status ?: ChapterAudioStatus.NONE
                            val isPlayingThis = playbackState.active &&
                                playbackState.bookId == book.id &&
                                playbackState.chapterIndex == idx &&
                                playbackState.isPlaying
                            val segmentsExpanded = expandedSegmentsChapter == idx
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = when (status) {
                                    ChapterAudioStatus.READY -> MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.5f)
                                    ChapterAudioStatus.GENERATING -> MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
                                    ChapterAudioStatus.ERROR -> MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.5f)
                                    else -> MaterialTheme.colorScheme.surfaceContainerLow
                                },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 12.dp, vertical = 8.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = "Гл. ${idx + 1}. ${ch.title.ifBlank { "Без названия" }}",
                                                style = MaterialTheme.typography.bodyMedium,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            val sub = when (status) {
                                                ChapterAudioStatus.READY -> buildString {
                                                    append(if (isPlayingThis) "Сейчас играет" else "Сохранена")
                                                    if ((st?.fileSizeBytes ?: 0L) > 0L) {
                                                        append(" · ${formatAudioSize(st!!.fileSizeBytes)}")
                                                    }
                                                    if (st?.isMultiVoice == true) append(" · по ролям")
                                                    if (!st?.fileExtension.isNullOrBlank()) {
                                                        append(" · ${st!!.fileExtension.uppercase()}")
                                                    }
                                                }
                                                ChapterAudioStatus.GENERATING -> "Озвучивается: ${st?.doneParagraphs ?: 0}/${st?.totalParagraphs ?: 0}"
                                                ChapterAudioStatus.QUEUED -> "В очереди"
                                                ChapterAudioStatus.ERROR -> st?.errorMessage ?: "Ошибка озвучки"
                                                ChapterAudioStatus.NONE -> {
                                                    val done = st?.doneParagraphs ?: 0
                                                    val total = st?.totalParagraphs ?: 0
                                                    if (done > 0 && total > 0) "В кэше: $done/$total абз." else "Не озвучена"
                                                }
                                            }
                                            Text(
                                                text = sub,
                                                style = MaterialTheme.typography.labelSmall,
                                                color = when (status) {
                                                    ChapterAudioStatus.READY -> MaterialTheme.colorScheme.secondary
                                                    ChapterAudioStatus.ERROR -> MaterialTheme.colorScheme.error
                                                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                                                },
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                        Spacer(Modifier.width(4.dp))
                                        when (status) {
                                            ChapterAudioStatus.READY -> {
                                                OutlinedButton(
                                                    onClick = {
                                                        ensureNotificationPermission()
                                                        chapterAudioManager.playChapterNow(
                                                            book = book,
                                                            parsedBook = parsed,
                                                            chapterIndex = idx,
                                                            companionData = companionData,
                                                            ttsController = ttsController,
                                                            forceEngineMode = TtsEngineMode.NEURAL_GEMINI
                                                        )
                                                    },
                                                    shape = RoundedCornerShape(10.dp),
                                                    modifier = Modifier
                                                        .heightIn(min = 48.dp)
                                                        .testTag("play_ready_chapter_$idx")
                                                ) {
                                                    Icon(
                                                        if (isPlayingThis) Icons.Rounded.Stop else Icons.Rounded.PlayArrow,
                                                        contentDescription = null,
                                                        modifier = Modifier.size(16.dp)
                                                    )
                                                    Spacer(Modifier.width(4.dp))
                                                    Text(if (isPlayingThis) "Пауза" else "Слушать")
                                                }
                                            }
                                            ChapterAudioStatus.GENERATING -> {
                                                CircularProgressIndicator(
                                                    modifier = Modifier.size(20.dp),
                                                    strokeWidth = 2.dp
                                                )
                                            }
                                            ChapterAudioStatus.ERROR -> {
                                                Icon(
                                                    Icons.Rounded.ErrorOutline,
                                                    contentDescription = "Ошибка",
                                                    tint = MaterialTheme.colorScheme.error,
                                                    modifier = Modifier.size(20.dp)
                                                )
                                            }
                                            else -> {
                                                TextButton(
                                                    onClick = {
                                                        startChapter = idx
                                                        chapterAudioManager.playChapterNow(
                                                            book = book,
                                                            parsedBook = parsed,
                                                            chapterIndex = idx,
                                                            companionData = companionData,
                                                            ttsController = ttsController
                                                        )
                                                        onShowMessage("Запущена глава ${idx + 1}")
                                                    },
                                                    modifier = Modifier.heightIn(min = 48.dp)
                                                ) {
                                                    Text("Вкл.")
                                                }
                                            }
                                        }
                                    }

                                    // Paragraphs / Export / Delete row for saved persistent chapter files
                                    if (status == ChapterAudioStatus.READY && (st?.fileSizeBytes ?: 0L) > 0L) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            TextButton(
                                                onClick = {
                                                    if (segmentsExpanded) {
                                                        expandedSegmentsChapter = null
                                                    } else {
                                                        expandedSegmentsChapter = idx
                                                        chapterAudioManager.loadChapterSegments(book.id, idx)
                                                    }
                                                },
                                                modifier = Modifier
                                                    .heightIn(min = 48.dp)
                                                    .testTag("toggle_segments_chapter_$idx")
                                            ) {
                                                Icon(
                                                    if (segmentsExpanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                                                    contentDescription = null,
                                                    modifier = Modifier.size(16.dp)
                                                )
                                                Spacer(Modifier.width(4.dp))
                                                Text("Абзацы")
                                            }
                                            Row(verticalAlignment = Alignment.CenterVertically) {
                                                TextButton(
                                                    onClick = {
                                                        val ok = chapterAudioManager.audiobookStore.shareChapterAudio(
                                                            context = context,
                                                            bookId = book.id,
                                                            chapterIndex = idx,
                                                            bookTitle = book.title,
                                                            chapterTitle = ch.title.ifBlank { "Глава ${idx + 1}" }
                                                        )
                                                        if (!ok) onShowMessage("Файл главы не найден для экспорта.")
                                                    },
                                                    modifier = Modifier
                                                        .heightIn(min = 48.dp)
                                                        .testTag("share_chapter_audio_$idx")
                                                ) {
                                                    Icon(Icons.Rounded.Share, contentDescription = null, modifier = Modifier.size(16.dp))
                                                    Spacer(Modifier.width(4.dp))
                                                    Text("Экспорт")
                                                }
                                                IconButton(
                                                    onClick = {
                                                        chapterAudioManager.deleteChapterAudio(book.id, idx)
                                                        if (expandedSegmentsChapter == idx) expandedSegmentsChapter = null
                                                        onShowMessage("Аудио главы ${idx + 1} удалено.")
                                                    },
                                                    modifier = Modifier.testTag("delete_chapter_audio_$idx")
                                                ) {
                                                    Icon(
                                                        Icons.Rounded.DeleteOutline,
                                                        contentDescription = "Удалить аудио главы",
                                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                                        modifier = Modifier.size(18.dp)
                                                    )
                                                }
                                            }
                                        }

                                        AnimatedVisibility(visible = segmentsExpanded) {
                                            ChapterSegmentsEditor(
                                                bookId = book.id,
                                                chapterIndex = idx,
                                                segments = chapterSegmentsMap["${book.id}_$idx"].orEmpty(),
                                                regeneratingSegmentKey = regeneratingSegmentKey,
                                                playingSegmentKey = playingSegmentKey,
                                                onPlaySegment = { segIdx ->
                                                    chapterAudioManager.playSegmentAudio(book.id, idx, segIdx) { err ->
                                                        onShowMessage(err)
                                                    }
                                                },
                                                onRegenerateSegment = { segIdx, pronText ->
                                                    chapterAudioManager.regenerateSegment(
                                                        book = book,
                                                        chapterIndex = idx,
                                                        segmentIndex = segIdx,
                                                        customPronunciationText = pronText
                                                    ) { res ->
                                                        res.onSuccess {
                                                            onShowMessage("Абзац ${segIdx + 1} переозвучен, глава пересобрана.")
                                                        }.onFailure { err ->
                                                            onShowMessage(err.localizedMessage ?: "Не удалось переозвучить абзац.")
                                                        }
                                                    }
                                                },
                                                modifier = Modifier.padding(top = 4.dp, bottom = 6.dp)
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
    }

    if (showVoiceDesigner) {
        VoiceProfileDesignerSheet(
            qwenClient = chapterAudioManager.qwenServerClient,
            initialProfile = designerInitialProfile,
            onPlaySample = { audio ->
                chapterAudioManager.playSampleBytes(audio.pcmBytes, audio.sampleRate, audio.container)
            },
            onSavedAndAssign = { created ->
                val currentPref = narratorProfileMap[book.id]?.preferredBaseModel?.ifBlank { QWEN_MODEL_BASE_1_7B }
                    ?: QWEN_MODEL_BASE_1_7B
                chapterAudioManager.saveNarratorProfile(
                    book.id,
                    BookNarratorProfile(
                        voiceId = created.voiceId,
                        displayName = created.displayName,
                        styleInstruction = created.instruct,
                        preferredBaseModel = currentPref
                    )
                )
                narratorRefreshKey++
                onShowMessage("Голос «${created.displayName}» назначен книге.")
            },
            onShowMessage = onShowMessage,
            onDismiss = {
                showVoiceDesigner = false
                designerInitialProfile = null
            }
        )
    }
}

private fun formatAudioSize(bytes: Long): String = when {
    bytes < 1024L -> "$bytes Б"
    bytes < 1024L * 1024L -> "${bytes / 1024L} КБ"
    else -> String.format(Locale.ROOT, "%.1f МБ", bytes / (1024.0 * 1024.0))
}
