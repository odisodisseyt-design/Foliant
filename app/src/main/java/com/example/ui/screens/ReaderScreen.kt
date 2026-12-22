package com.example.ui.screens

import android.app.Activity
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.FormatListBulleted
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.BookmarkAdd
import androidx.compose.material.icons.rounded.FormatLineSpacing
import androidx.compose.material.icons.rounded.Groups
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.RecordVoiceOver
import androidx.compose.material.icons.rounded.TextFields
import androidx.compose.material.icons.rounded.Translate
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.core.findActivity
import com.example.data.AiCompanionService
import com.example.data.AnnotationRecord
import com.example.data.BlockKind
import com.example.data.BookChapter
import com.example.data.BookOpenAction
import com.example.data.BookRecord
import com.example.data.ChapterTranslationStatus
import com.example.data.GeminiSettingsStore
import com.example.data.PageMode
import com.example.data.ParsedBook
import com.example.data.ReaderSettings
import com.example.data.TextBlock
import com.example.data.TextDisplayMode
import com.example.data.TranslatedChapter
import com.example.engine.BookStorage
import com.example.engine.ChapterAudioManager
import com.example.ui.state.UiState
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.highlightPigment
import com.example.ui.theme.isDarkTheme
import com.example.ui.theme.toFontFamily
import com.example.ui.viewmodel.ReaderViewModel
import kotlin.math.roundToInt

@Composable
fun ReaderScreen(
    book: BookRecord,
    readerViewModel: ReaderViewModel,
    settings: ReaderSettings,
    bookAnnotations: List<AnnotationRecord>,
    onUpdateSettings: ((ReaderSettings) -> ReaderSettings) -> Unit,
    onBack: () -> Unit,
    openAction: BookOpenAction = BookOpenAction.READ,
    geminiSettingsStore: GeminiSettingsStore? = null,
    companionService: AiCompanionService? = null,
    chapterAudioManager: ChapterAudioManager? = null,
    bookStorage: BookStorage? = null
) {
    val context = LocalContext.current
    val activity: Activity? = remember(context) { context.findActivity() }
    val snackbarHostState = remember { SnackbarHostState() }

    val bookState by readerViewModel.bookState.collectAsState()
    val currentChapterIndex by readerViewModel.currentChapterIndex.collectAsState()
    val currentParagraphIndex by readerViewModel.currentParagraphIndex.collectAsState()
    val progressPercent by readerViewModel.progressPercent.collectAsState()
    val brightnessOverride by readerViewModel.brightnessOverride.collectAsState()
    val toastMessage by readerViewModel.toastMessage.collectAsState()
    val pdfFile by readerViewModel.pdfFile.collectAsState()
    val ttsState by readerViewModel.ttsState.collectAsState()
    val aiMessages by readerViewModel.aiMessages.collectAsState()
    val aiStreamState by readerViewModel.aiStreamState.collectAsState()
    val lookupState by readerViewModel.lookupState.collectAsState()
    val explainState by readerViewModel.explainState.collectAsState()
    val companionData by readerViewModel.companionData.collectAsState()
    val translationProgress by readerViewModel.translationProgress.collectAsState()
    val handbookLoading by readerViewModel.handbookLoading.collectAsState()
    val handbookError by readerViewModel.handbookError.collectAsState()

    var hudVisible by remember { mutableStateOf(false) }
    var showThemeSheet by remember { mutableStateOf(false) }
    var showFontSheet by remember { mutableStateOf(false) }
    var showSpacingSheet by remember { mutableStateOf(false) }
    var showChapterAudioSheet by remember { mutableStateOf(false) }
    var showTocSheet by remember { mutableStateOf(false) }
    var showAiSheet by remember { mutableStateOf(false) }
    var showTranslationSheet by remember { mutableStateOf(false) }
    var showHandbookSheet by remember { mutableStateOf(false) }
    var selectedBlock by remember { mutableStateOf<Pair<Int, TextBlock>?>(null) }
    var openActionConsumed by remember(book.id, openAction) { mutableStateOf(false) }

    LaunchedEffect(bookState, openAction) {
        if (openActionConsumed || openAction == BookOpenAction.READ) return@LaunchedEffect
        val parsed = (bookState as? UiState.Success)?.data ?: return@LaunchedEffect
        openActionConsumed = true
        when (openAction) {
            BookOpenAction.TRANSLATE_ALL -> {
                showTranslationSheet = true
                if (!parsed.isPdf && !translationProgress.running) {
                    val hasRemaining = parsed.chapters.any { ch ->
                        companionData.translations[ch.index]?.status != ChapterTranslationStatus.DONE
                    }
                    if (hasRemaining) {
                        readerViewModel.translateEntireBook()
                    }
                }
            }
            BookOpenAction.OPEN_AUDIO -> {
                showChapterAudioSheet = true
            }
            BookOpenAction.READ -> Unit
        }
    }

    BackHandler {
        readerViewModel.saveProgressImmediately()
        readerViewModel.ttsController.stop(hideBar = true)
        onBack()
    }

    // Apply optional local brightness override while reading
    LaunchedEffect(brightnessOverride) {
        val window = activity?.window ?: return@LaunchedEffect
        val lp = window.attributes
        lp.screenBrightness = brightnessOverride ?: WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
        window.attributes = lp
    }
    DisposableEffect(Unit) {
        onDispose {
            val window = activity?.window ?: return@onDispose
            val lp = window.attributes
            lp.screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
            window.attributes = lp
        }
    }

    LaunchedEffect(toastMessage) {
        val msg = toastMessage ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(msg)
        readerViewModel.clearToast()
    }

    val isDark = settings.readerTheme.isDarkTheme()

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
    ) {
        when (val state = bookState) {
            UiState.Loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.height(12.dp))
                    Text("Открываем книгу…", style = MaterialTheme.typography.bodyMedium)
                }
            }
            is UiState.Error -> Column(
                modifier = Modifier
                    .fillMaxSize()
                    .windowInsetsPadding(WindowInsets.statusBars)
                    .padding(28.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                Text(state.message, textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyLarge)
                Spacer(Modifier.height(16.dp))
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.clickable { onBack() }
                ) {
                    Text(
                        "Вернуться на Полку",
                        color = MaterialTheme.colorScheme.onPrimary,
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp)
                    )
                }
            }
            is UiState.Success -> {
                val parsed = state.data
                val activeChapter = parsed.chapters.getOrNull(currentChapterIndex) ?: parsed.chapters.first()
                val activeTranslation = companionData.translations[currentChapterIndex]
                val displayChapterTitle = if (companionData.displayMode != TextDisplayMode.ORIGINAL && !activeTranslation?.translatedTitle.isNullOrBlank()) {
                    activeTranslation!!.translatedTitle
                } else {
                    activeChapter.title
                }

                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .windowInsetsPadding(WindowInsets.statusBars)
                        .windowInsetsPadding(WindowInsets.navigationBars)
                ) {
                    // Subtle running header
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 20.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = displayChapterTitle,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.72f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        if (translationProgress.running) {
                            Spacer(Modifier.width(8.dp))
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = MaterialTheme.colorScheme.primaryContainer,
                                modifier = Modifier.clickable { showTranslationSheet = true }
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    CircularProgressIndicator(modifier = Modifier.size(10.dp), strokeWidth = 1.5.dp)
                                    Text(
                                        text = "${translationProgress.completedChapters}/${translationProgress.totalChapters}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onPrimaryContainer
                                    )
                                }
                            }
                        }
                        Spacer(Modifier.width(12.dp))
                        Text(
                            text = "${progressPercent.roundToInt()}%",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.72f)
                        )
                    }

                    // Main reading area
                    Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                        if (parsed.isPdf && pdfFile != null) {
                            ReaderPdfView(
                                pdfFile = pdfFile!!,
                                pageIndex = currentChapterIndex,
                                pageCount = parsed.pdfPageCount,
                                theme = settings.readerTheme,
                                onPageChange = { p -> readerViewModel.navigateTo(p, 0) },
                                onTapCenter = { hudVisible = !hudVisible }
                            )
                        } else if (settings.readerPageMode == PageMode.PAGED) {
                            PagedTextReader(
                                parsed = parsed,
                                currentChapterIndex = currentChapterIndex,
                                currentParagraphIndex = currentParagraphIndex,
                                activeTtsParagraph = ttsState.activeParagraphIndex,
                                settings = settings,
                                isDark = isDark,
                                bookAnnotations = bookAnnotations,
                                displayMode = companionData.displayMode,
                                translations = companionData.translations,
                                onChapterChanged = { idx -> readerViewModel.navigateTo(idx, 0) },
                                onParagraphVisible = { idx -> readerViewModel.updateParagraphPosition(idx) },
                                onTapCenter = { hudVisible = !hudVisible },
                                onSelectBlock = { chIdx, block ->
                                    readerViewModel.resetSelectionAiStates()
                                    selectedBlock = chIdx to block
                                }
                            )
                        } else {
                            ContinuousChapterReader(
                                chapter = activeChapter,
                                initialParagraph = currentParagraphIndex,
                                activeTtsParagraph = ttsState.activeParagraphIndex,
                                settings = settings,
                                isDark = isDark,
                                annotations = bookAnnotations.filter { it.chapterIndex.toInt() == currentChapterIndex },
                                displayMode = companionData.displayMode,
                                chapterTranslation = activeTranslation,
                                onParagraphVisible = { idx -> readerViewModel.updateParagraphPosition(idx) },
                                onTapCenter = { hudVisible = !hudVisible },
                                onBlockClick = { block ->
                                    readerViewModel.resetSelectionAiStates()
                                    selectedBlock = activeChapter.index to block
                                }
                            )
                        }
                    }

                    // Subtle bottom reading progress hairline
                    LinearProgressIndicator(
                        progress = { (progressPercent / 100.0).toFloat().coerceIn(0f, 1f) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(2.dp),
                        color = MaterialTheme.colorScheme.primary.copy(alpha = 0.65f),
                        trackColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)
                    )

                    // Floating TTS bar when visible
                    AnimatedVisibility(visible = ttsState.visible) {
                        TtsMiniPlayerBar(
                            ttsState = ttsState,
                            onTogglePlayPause = { readerViewModel.ttsController.togglePlayPause() },
                            onPrev = { readerViewModel.ttsController.skipPrev() },
                            onNext = { readerViewModel.ttsController.skipNext() },
                            onSpeedChange = { sp ->
                                readerViewModel.ttsController.setSpeed(sp)
                                onUpdateSettings { it.copy(ttsSpeed = sp.toDouble()) }
                            },
                            onPitchChange = { p ->
                                readerViewModel.ttsController.setPitch(p)
                                onUpdateSettings { it.copy(ttsPitch = p.toDouble()) }
                            },
                            onEngineModeChange = { mode -> readerViewModel.ttsController.setEngineMode(mode) },
                            onNeuralTtsProviderChange = { provider -> readerViewModel.ttsController.setNeuralTtsProvider(provider) },
                            onGeminiVoiceChange = { voice -> readerViewModel.ttsController.setGeminiVoice(voice) },
                            onGeminiStyleChange = { style -> readerViewModel.ttsController.setGeminiStyle(style) },
                            onPausePresetChange = { preset -> readerViewModel.ttsController.setPausePreset(preset) },
                            onExpressiveChange = { enabled -> readerViewModel.ttsController.setExpressiveIntonation(enabled) },
                            onSystemVoiceChange = { name -> readerViewModel.ttsController.setSystemVoice(name) },
                            onLanguageChange = { tag -> readerViewModel.ttsController.setLanguageTag(tag) },
                            onSleepTimer = { mins, stopEnd -> readerViewModel.ttsController.setSleepTimer(mins, stopEnd) },
                            onClose = { readerViewModel.ttsController.stop(hideBar = true) }
                        )
                    }

                    // Background saved-chapter audiobook mini-player (speed 0.75-2.0x + sleep timer)
                    val audiobookPlaybackState by com.example.engine.AudiobookPlaybackService.playbackState.collectAsState()
                    AnimatedVisibility(visible = audiobookPlaybackState.active && !ttsState.visible) {
                        AudiobookMiniPlayerBar(
                            playbackState = audiobookPlaybackState,
                            defaultExpanded = false,
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp)
                        )
                    }
                }

                // Top HUD overlay
                AnimatedVisibility(
                    visible = hudVisible,
                    enter = slideInVertically { -it } + fadeIn(),
                    exit = slideOutVertically { -it } + fadeOut(),
                    modifier = Modifier.align(Alignment.TopCenter)
                ) {
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainer.copy(alpha = 0.96f),
                        tonalElevation = 4.dp,
                        shadowElevation = 6.dp,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .windowInsetsPadding(WindowInsets.statusBars)
                                .padding(horizontal = 4.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            IconButton(
                                onClick = {
                                    readerViewModel.saveProgressImmediately()
                                    readerViewModel.ttsController.stop(hideBar = true)
                                    onBack()
                                },
                                modifier = Modifier.testTag("reader_back_button")
                            ) {
                                Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Назад")
                            }
                            Column(modifier = Modifier.weight(1f).padding(horizontal = 4.dp)) {
                                Text(
                                    text = parsed.title,
                                    style = MaterialTheme.typography.titleSmall,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = activeChapter.title,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            IconButton(
                                onClick = { readerViewModel.toggleBookmarkAtCurrent() },
                                modifier = Modifier.testTag("reader_bookmark_button")
                            ) {
                                Icon(Icons.Rounded.BookmarkAdd, contentDescription = "Добавить закладку")
                            }
                            IconButton(
                                onClick = { hudVisible = false; showAiSheet = true },
                                modifier = Modifier.testTag("reader_ai_button")
                            ) {
                                Icon(
                                    Icons.Rounded.AutoAwesome,
                                    contentDescription = "ИИ-помощник",
                                    tint = MaterialTheme.colorScheme.primary
                                )
                            }
                        }
                    }
                }

                // Bottom HUD overlay
                AnimatedVisibility(
                    visible = hudVisible,
                    enter = slideInVertically { it } + fadeIn(),
                    exit = slideOutVertically { it } + fadeOut(),
                    modifier = Modifier.align(Alignment.BottomCenter)
                ) {
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainer.copy(alpha = 0.96f),
                        tonalElevation = 4.dp,
                        shadowElevation = 6.dp,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .windowInsetsPadding(WindowInsets.navigationBars)
                                .padding(horizontal = 16.dp, vertical = 10.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    text = if (parsed.isPdf) "Стр. ${currentChapterIndex + 1} / ${parsed.pdfPageCount}"
                                    else "Глава ${currentChapterIndex + 1} / ${parsed.totalChaptersCount}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Text(
                                    text = "${progressPercent.roundToInt()}%",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                            Slider(
                                value = (progressPercent / 100.0).toFloat().coerceIn(0f, 1f),
                                onValueChange = { frac -> readerViewModel.jumpByProgressFraction(frac) }
                            )
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                HudToolButton(
                                    icon = Icons.AutoMirrored.Rounded.FormatListBulleted,
                                    label = "Главы",
                                    tag = "reader_toc_button",
                                    onClick = { hudVisible = false; showTocSheet = true }
                                )
                                HudToolButton(
                                    icon = Icons.Rounded.RecordVoiceOver,
                                    label = "Озвучка",
                                    tag = "reader_tts_button",
                                    onClick = {
                                        hudVisible = false
                                        if (geminiSettingsStore != null && companionService != null &&
                                            chapterAudioManager != null && bookStorage != null
                                        ) {
                                            showChapterAudioSheet = true
                                        } else {
                                            readerViewModel.startTtsFrom(currentParagraphIndex, settings)
                                        }
                                    }
                                )
                                HudToolButton(
                                    icon = Icons.Rounded.Translate,
                                    label = "Перевод",
                                    tag = "reader_translate_button",
                                    onClick = { hudVisible = false; showTranslationSheet = true }
                                )
                                HudToolButton(
                                    icon = Icons.Rounded.Palette,
                                    label = "Тема",
                                    tag = "reader_theme_button",
                                    onClick = { hudVisible = false; showThemeSheet = true }
                                )
                                HudToolButton(
                                    icon = Icons.Rounded.TextFields,
                                    label = "Шрифт",
                                    tag = "reader_font_button",
                                    onClick = { hudVisible = false; showFontSheet = true }
                                )
                                HudToolButton(
                                    icon = Icons.Rounded.FormatLineSpacing,
                                    label = "Отступы",
                                    tag = "reader_spacing_button",
                                    onClick = { hudVisible = false; showSpacingSheet = true }
                                )
                                HudToolButton(
                                    icon = Icons.Rounded.Groups,
                                    label = "Герои",
                                    tag = "reader_handbook_button",
                                    onClick = { hudVisible = false; showHandbookSheet = true }
                                )
                            }
                        }
                    }
                }

                // Separate focused Bottom Sheets
                if (showThemeSheet) {
                    ThemeSettingsSheet(
                        settings = settings,
                        brightnessOverride = brightnessOverride,
                        onBrightnessChange = { readerViewModel.setBrightnessOverride(it) },
                        onUpdate = onUpdateSettings,
                        onDismiss = { showThemeSheet = false }
                    )
                }

                if (showFontSheet) {
                    FontSettingsSheet(
                        settings = settings,
                        onUpdate = onUpdateSettings,
                        onDismiss = { showFontSheet = false }
                    )
                }

                if (showSpacingSheet) {
                    SpacingSettingsSheet(
                        settings = settings,
                        onUpdate = onUpdateSettings,
                        onDismiss = { showSpacingSheet = false }
                    )
                }

                if (showChapterAudioSheet &&
                    geminiSettingsStore != null &&
                    companionService != null &&
                    chapterAudioManager != null &&
                    bookStorage != null
                ) {
                    ChapterAudioSheet(
                        book = book,
                        initialChapterIndex = currentChapterIndex,
                        geminiSettingsStore = geminiSettingsStore,
                        companionService = companionService,
                        chapterAudioManager = chapterAudioManager,
                        ttsController = readerViewModel.ttsController,
                        bookStorage = bookStorage,
                        parsedBookPreloaded = parsed,
                        companionData = companionData,
                        onShowMessage = { msg -> readerViewModel.showToastMessage(msg) },
                        onDismiss = { showChapterAudioSheet = false }
                    )
                }

                if (showTocSheet) {
                    TocAndSearchSheet(
                        parsedBook = parsed,
                        currentChapterIndex = currentChapterIndex,
                        bookAnnotations = bookAnnotations,
                        onSearch = { q -> readerViewModel.searchInBook(q) },
                        onJump = { ch, p -> readerViewModel.navigateTo(ch, p) },
                        onDismiss = { showTocSheet = false }
                    )
                }

                if (showAiSheet) {
                    AiCompanionSheet(
                        bookTitle = parsed.title,
                        chapterTitle = displayChapterTitle,
                        messages = aiMessages,
                        streamState = aiStreamState,
                        onSendPrompt = { display, full -> readerViewModel.sendAiMessage(display, full) },
                        onClearChat = { readerViewModel.clearAiChat() },
                        onDismiss = { showAiSheet = false }
                    )
                }

                if (showTranslationSheet) {
                    TranslationAndGlossarySheet(
                        parsedBook = parsed,
                        currentChapterIndex = currentChapterIndex,
                        companionData = companionData,
                        progress = translationProgress,
                        onSelectDisplayMode = { readerViewModel.setDisplayMode(it) },
                        onSelectStyle = { readerViewModel.setTranslationStyle(it) },
                        onTranslateCurrent = { readerViewModel.translateCurrentChapter() },
                        onTranslateAll = { readerViewModel.translateEntireBook() },
                        onPause = { readerViewModel.pauseTranslation() },
                        onClearAll = { readerViewModel.clearTranslations() },
                        onAddGlossary = { orig, trans, cat, note ->
                            readerViewModel.addManualGlossaryEntry(orig, trans, cat, note)
                        },
                        onUpdateGlossary = { readerViewModel.updateGlossaryEntry(it) },
                        onDeleteGlossary = { readerViewModel.deleteGlossaryEntry(it) },
                        onJumpToChapter = { ch -> readerViewModel.navigateTo(ch, 0) },
                        onDismiss = { showTranslationSheet = false }
                    )
                }

                if (showHandbookSheet) {
                    HandbookSheet(
                        currentChapterIndex = currentChapterIndex,
                        companionData = companionData,
                        loading = handbookLoading,
                        errorMessage = handbookError,
                        onRefresh = { readerViewModel.refreshHandbook() },
                        onJumpToChapter = { ch -> readerViewModel.navigateTo(ch, 0) },
                        onDismiss = { showHandbookSheet = false }
                    )
                }

                selectedBlock?.let { (chIdx, block) ->
                    val displayedBlockText = if (companionData.displayMode == TextDisplayMode.TRANSLATED) {
                        companionData.translations[chIdx]?.blocks?.get(block.index) ?: block.text
                    } else {
                        block.text
                    }
                    SelectionActionSheet(
                        paragraphText = displayedBlockText,
                        paragraphIndex = block.index,
                        targetLanguage = settings.targetLanguage,
                        lookupState = lookupState,
                        explainState = explainState,
                        onLookup = { frag ->
                            readerViewModel.lookupSelection(frag, displayedBlockText, settings.targetLanguage)
                        },
                        onExplain = { frag ->
                            readerViewModel.explainSelection(frag, displayedBlockText)
                        },
                        onSaveWord = { card ->
                            readerViewModel.saveWordToVocabulary(card, displayedBlockText)
                        },
                        onSaveHighlight = { quote, note, color ->
                            readerViewModel.saveHighlight(chIdx, block.index, quote, note, color)
                        },
                        onSpeakWord = { word, lang ->
                            readerViewModel.ttsController.speakOneShot(word, lang)
                        },
                        onSpeakFromHere = {
                            readerViewModel.startTtsFrom(block.index, settings)
                        },
                        onDismiss = { selectedBlock = null }
                    )
                }
            }
        }

        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .windowInsetsPadding(WindowInsets.navigationBars)
                .padding(bottom = 16.dp)
        )
    }
}

@Composable
private fun HudToolButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    tag: String,
    onClick: () -> Unit
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 8.dp)
            .testTag(tag)
    ) {
        Icon(icon, contentDescription = label, modifier = Modifier.size(22.dp))
        Spacer(Modifier.height(3.dp))
        Text(label, style = MaterialTheme.typography.labelSmall, maxLines = 1)
    }
}

@Composable
private fun PagedTextReader(
    parsed: ParsedBook,
    currentChapterIndex: Int,
    currentParagraphIndex: Int,
    activeTtsParagraph: Int,
    settings: ReaderSettings,
    isDark: Boolean,
    bookAnnotations: List<AnnotationRecord>,
    displayMode: TextDisplayMode,
    translations: Map<Int, TranslatedChapter>,
    onChapterChanged: (Int) -> Unit,
    onParagraphVisible: (Int) -> Unit,
    onTapCenter: () -> Unit,
    onSelectBlock: (Int, TextBlock) -> Unit
) {
    val pagerState = rememberPagerState(
        initialPage = currentChapterIndex.coerceIn(0, (parsed.chapters.size - 1).coerceAtLeast(0)),
        pageCount = { parsed.chapters.size }
    )

    LaunchedEffect(currentChapterIndex) {
        val safeTarget = currentChapterIndex.coerceIn(0, (parsed.chapters.size - 1).coerceAtLeast(0))
        if (pagerState.currentPage != safeTarget) {
            pagerState.scrollToPage(safeTarget)
        }
    }

    LaunchedEffect(pagerState.currentPage) {
        if (pagerState.currentPage != currentChapterIndex) {
            onChapterChanged(pagerState.currentPage)
        }
    }

    HorizontalPager(state = pagerState, modifier = Modifier.fillMaxSize()) { page ->
        val chapter = parsed.chapters[page]
        ContinuousChapterReader(
            chapter = chapter,
            initialParagraph = if (page == currentChapterIndex) currentParagraphIndex else 0,
            activeTtsParagraph = if (page == currentChapterIndex) activeTtsParagraph else -1,
            settings = settings,
            isDark = isDark,
            annotations = bookAnnotations.filter { it.chapterIndex.toInt() == chapter.index },
            displayMode = displayMode,
            chapterTranslation = translations[chapter.index],
            onParagraphVisible = { idx ->
                if (page == pagerState.currentPage) onParagraphVisible(idx)
            },
            onTapCenter = onTapCenter,
            onBlockClick = { block -> onSelectBlock(chapter.index, block) }
        )
    }
}

@Composable
private fun ContinuousChapterReader(
    chapter: BookChapter,
    initialParagraph: Int,
    activeTtsParagraph: Int,
    settings: ReaderSettings,
    isDark: Boolean,
    annotations: List<AnnotationRecord>,
    displayMode: TextDisplayMode,
    chapterTranslation: TranslatedChapter?,
    onParagraphVisible: (Int) -> Unit,
    onTapCenter: () -> Unit,
    onBlockClick: (TextBlock) -> Unit
) {
    val listState = rememberLazyListState(
        initialFirstVisibleItemIndex = initialParagraph.coerceIn(0, (chapter.blocks.size - 1).coerceAtLeast(0))
    )

    LaunchedEffect(activeTtsParagraph) {
        if (activeTtsParagraph in chapter.blocks.indices) {
            listState.animateScrollToItem(activeTtsParagraph)
        }
    }

    val firstVisible by remember { derivedStateOf { listState.firstVisibleItemIndex } }
    LaunchedEffect(firstVisible) {
        onParagraphVisible(firstVisible)
    }

    val fontFamily = settings.readerFont.toFontFamily()
    val fontSizeInt = settings.fontSizeSp.toInt()
    val bodyFontSize = fontSizeInt.sp
    val bodyLineHeight = (fontSizeInt.toFloat() * settings.lineHeightMultiplier.toFloat()).sp
    val textAlign = if (settings.justifyText) TextAlign.Justify else TextAlign.Start
    val accentColor = MaterialTheme.colorScheme.primary

    Box(
        modifier = Modifier
            .fillMaxSize()
            .pointerInput(Unit) {
                detectTapGestures(onTap = { onTapCenter() })
            },
        contentAlignment = Alignment.TopCenter
    ) {
        LazyColumn(
            state = listState,
            contentPadding = PaddingValues(
                start = settings.horizontalMarginDp.toInt().dp,
                end = settings.horizontalMarginDp.toInt().dp,
                top = 18.dp,
                bottom = 96.dp
            ),
            verticalArrangement = Arrangement.spacedBy(settings.paragraphSpacingDp.toInt().dp),
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 680.dp)
        ) {
            items(chapter.blocks, key = { "${chapter.index}_${it.index}" }) { block ->
                val matchingHighlight = annotations.firstOrNull { it.paragraphIndex.toInt() == block.index }
                val isTtsActive = activeTtsParagraph == block.index
                val bgColor = when {
                    isTtsActive -> accentColor.copy(alpha = if (isDark) 0.24f else 0.14f)
                    matchingHighlight != null -> highlightPigment(matchingHighlight.highlightColor, isDark)
                    else -> androidx.compose.ui.graphics.Color.Transparent
                }

                val translatedText = chapterTranslation?.blocks?.get(block.index)?.takeIf { it.isNotBlank() }
                val primaryText = when (displayMode) {
                    TextDisplayMode.ORIGINAL -> block.text
                    TextDisplayMode.TRANSLATED -> translatedText ?: block.text
                    TextDisplayMode.BILINGUAL -> translatedText ?: block.text
                }
                val showBilingualOriginal = displayMode == TextDisplayMode.BILINGUAL && translatedText != null

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .background(bgColor)
                        .clickable { onBlockClick(block) }
                        .padding(horizontal = if (isTtsActive || matchingHighlight != null) 8.dp else 0.dp, vertical = 2.dp)
                ) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        if (showBilingualOriginal) {
                            Text(
                                text = block.text,
                                fontFamily = fontFamily,
                                fontSize = (fontSizeInt - 3).coerceAtLeast(11).sp,
                                lineHeight = ((fontSizeInt - 3).coerceAtLeast(11) * 1.4f).sp,
                                fontStyle = FontStyle.Italic,
                                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.78f),
                                modifier = Modifier.padding(bottom = 3.dp)
                            )
                        }
                        when (block.kind) {
                            BlockKind.HEADING -> Text(
                                text = primaryText,
                                fontFamily = fontFamily,
                                fontSize = (fontSizeInt + 8).sp,
                                lineHeight = ((fontSizeInt + 8) * 1.25f).sp,
                                fontWeight = FontWeight.Medium,
                                color = MaterialTheme.colorScheme.onBackground,
                                modifier = Modifier.padding(top = 10.dp, bottom = 6.dp)
                            )
                            BlockKind.SUBHEADING -> Text(
                                text = primaryText,
                                fontFamily = fontFamily,
                                fontSize = (fontSizeInt + 3).sp,
                                lineHeight = ((fontSizeInt + 3) * 1.32f).sp,
                                fontWeight = FontWeight.Medium,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.padding(top = 8.dp, bottom = 2.dp)
                            )
                            BlockKind.QUOTE, BlockKind.EPIGRAPH -> Text(
                                text = primaryText,
                                fontFamily = fontFamily,
                                fontSize = (fontSizeInt - 1).coerceAtLeast(12).sp,
                                lineHeight = bodyLineHeight,
                                fontStyle = FontStyle.Italic,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier
                                    .drawBehind {
                                        drawLine(
                                            color = accentColor.copy(alpha = 0.65f),
                                            start = Offset(0f, 4f),
                                            end = Offset(0f, size.height - 4f),
                                            strokeWidth = 6f
                                        )
                                    }
                                    .padding(start = 14.dp, top = 4.dp, bottom = 4.dp)
                            )
                            BlockKind.POEM -> Text(
                                text = primaryText,
                                fontFamily = fontFamily,
                                fontSize = bodyFontSize,
                                lineHeight = bodyLineHeight,
                                fontStyle = FontStyle.Italic,
                                color = MaterialTheme.colorScheme.onBackground,
                                modifier = Modifier.padding(start = 16.dp)
                            )
                            BlockKind.CODE -> Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = MaterialTheme.colorScheme.surfaceContainerLow,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(
                                    text = primaryText,
                                    fontFamily = JetBrainsMonoFontFamily,
                                    fontSize = (fontSizeInt - 3).coerceAtLeast(11).sp,
                                    lineHeight = (fontSizeInt + 2).sp,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    modifier = Modifier.padding(12.dp)
                                )
                            }
                            BlockKind.PARAGRAPH -> Text(
                                text = primaryText,
                                fontFamily = fontFamily,
                                fontSize = bodyFontSize,
                                lineHeight = bodyLineHeight,
                                textAlign = textAlign,
                                color = MaterialTheme.colorScheme.onBackground
                            )
                        }
                    }
                }
            }
        }
    }
}
