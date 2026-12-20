package com.example.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Book
import androidx.compose.material.icons.outlined.FormatQuote
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.Translate
import androidx.compose.material.icons.rounded.Book
import androidx.compose.material.icons.rounded.FormatQuote
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Translate
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.example.data.AiAssistantRepository
import com.example.data.AiCompanionService
import com.example.data.BookCompanionStore
import com.example.data.BookRecord
import com.example.data.FoliantDataSource
import com.example.data.GeminiSettingsStore
import com.example.data.LOCAL_USER_ID
import com.example.data.LocalFoliantRepository
import com.example.engine.BookStorage
import com.example.engine.TtsController
import com.example.ui.screens.LibraryScreen
import com.example.ui.screens.ProfileScreen
import com.example.ui.screens.QuotesScreen
import com.example.ui.screens.ReaderScreen
import com.example.ui.screens.VocabularyScreen
import com.example.ui.state.UiState
import com.example.ui.theme.FoliantTheme
import com.example.ui.viewmodel.MainViewModel
import com.example.ui.viewmodel.ReaderViewModel

enum class HomeTab(
    val label: String,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector
) {
    LIBRARY("Полка", Icons.Rounded.Book, Icons.Outlined.Book),
    VOCABULARY("Словарь", Icons.Rounded.Translate, Icons.Outlined.Translate),
    QUOTES("Цитаты", Icons.Rounded.FormatQuote, Icons.Outlined.FormatQuote),
    PROFILE("Профиль", Icons.Rounded.Person, Icons.Outlined.Person)
}

@Composable
fun FoliantAppRoot() {
    val context = LocalContext.current.applicationContext
    val uid = LOCAL_USER_ID

    val repository: FoliantDataSource = remember(context) { LocalFoliantRepository(context) }
    val geminiSettingsStore = remember(context) { GeminiSettingsStore(context) }
    val companionStore = remember(context) { BookCompanionStore(context) }
    val aiRepository = remember(geminiSettingsStore) { AiAssistantRepository(geminiSettingsStore) }
    val companionService = remember(geminiSettingsStore) { AiCompanionService(geminiSettingsStore) }
    val bookStorage = remember(context) { BookStorage(context) }
    val ttsController = remember(context, geminiSettingsStore, companionService, companionStore) {
        TtsController(
            context = context,
            settingsStore = geminiSettingsStore,
            companionService = companionService,
            companionStore = companionStore
        )
    }

    DisposableEffect(ttsController) {
        onDispose { ttsController.release() }
    }

    val mainViewModel: MainViewModel = viewModel(
        key = uid,
        factory = viewModelFactory {
            initializer {
                MainViewModel(
                    uid = uid,
                    repository = repository,
                    bookStorage = bookStorage
                )
            }
        }
    )

    val settings by mainViewModel.settingsState.collectAsState()
    val annotationsState by mainViewModel.annotationsState.collectAsState()
    val toastMessage by mainViewModel.toastMessage.collectAsState()

    var activeTab by remember { mutableStateOf(HomeTab.LIBRARY) }
    var openedBook by remember { mutableStateOf<BookRecord?>(null) }
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(toastMessage) {
        val msg = toastMessage ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(msg)
        mainViewModel.clearToast()
    }

    // Back from secondary tabs returns to Library tab
    BackHandler(enabled = openedBook == null && activeTab != HomeTab.LIBRARY) {
        activeTab = HomeTab.LIBRARY
    }

    FoliantTheme(readerTheme = settings.readerTheme) {
        AnimatedContent(
            targetState = openedBook,
            transitionSpec = { fadeIn() togetherWith fadeOut() },
            label = "reader_transition"
        ) { book ->
            if (book != null) {
                val readerKey = "${uid}_${book.id}_${book.currentChapterIndex}_${book.currentParagraphIndex}"
                val readerViewModel: ReaderViewModel = viewModel(
                    key = readerKey,
                    factory = viewModelFactory {
                        initializer {
                            ReaderViewModel(
                                book = book,
                                repository = repository,
                                aiRepository = aiRepository,
                                companionService = companionService,
                                companionStore = companionStore,
                                bookStorage = bookStorage,
                                ttsController = ttsController
                            )
                        }
                    }
                )
                val bookAnnotations = (annotationsState as? UiState.Success)?.data
                    ?.filter { it.bookId == book.id }
                    .orEmpty()

                ReaderScreen(
                    book = book,
                    readerViewModel = readerViewModel,
                    settings = settings,
                    bookAnnotations = bookAnnotations,
                    onUpdateSettings = { transform -> mainViewModel.updateSettings(transform) },
                    onBack = { openedBook = null }
                )
            } else {
                BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
                    val useRail = maxWidth >= 600.dp

                    if (useRail) {
                        Scaffold(
                            snackbarHost = { SnackbarHost(snackbarHostState) },
                            contentWindowInsets = WindowInsets(0, 0, 0, 0)
                        ) { innerPadding ->
                            Row(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(innerPadding)
                                    .windowInsetsPadding(WindowInsets.statusBars)
                                    .windowInsetsPadding(WindowInsets.navigationBars)
                            ) {
                                NavigationRail {
                                    HomeTab.entries.forEach { tab ->
                                        val selected = activeTab == tab
                                        NavigationRailItem(
                                            selected = selected,
                                            onClick = { activeTab = tab },
                                            icon = {
                                                Icon(
                                                    if (selected) tab.selectedIcon else tab.unselectedIcon,
                                                    contentDescription = tab.label
                                                )
                                            },
                                            label = { Text(tab.label) },
                                            modifier = Modifier.testTag("nav_rail_${tab.name.lowercase()}")
                                        )
                                    }
                                }
                                Box(modifier = Modifier.weight(1f).fillMaxSize()) {
                                    HomeTabContent(
                                        activeTab = activeTab,
                                        mainViewModel = mainViewModel,
                                        geminiSettingsStore = geminiSettingsStore,
                                        companionStore = companionStore,
                                        onOpenBook = { openedBook = it }
                                    )
                                }
                            }
                        }
                    } else {
                        Scaffold(
                            snackbarHost = { SnackbarHost(snackbarHostState) },
                            contentWindowInsets = WindowInsets(0, 0, 0, 0),
                            bottomBar = {
                                NavigationBar(
                                    containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                                    windowInsets = WindowInsets.navigationBars
                                ) {
                                    HomeTab.entries.forEach { tab ->
                                        val selected = activeTab == tab
                                        NavigationBarItem(
                                            selected = selected,
                                            onClick = { activeTab = tab },
                                            icon = {
                                                Icon(
                                                    if (selected) tab.selectedIcon else tab.unselectedIcon,
                                                    contentDescription = tab.label
                                                )
                                            },
                                            label = { Text(tab.label) },
                                            modifier = Modifier.testTag("nav_bar_${tab.name.lowercase()}")
                                        )
                                    }
                                }
                            }
                        ) { innerPadding ->
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(innerPadding)
                                    .windowInsetsPadding(WindowInsets.statusBars)
                            ) {
                                HomeTabContent(
                                    activeTab = activeTab,
                                    mainViewModel = mainViewModel,
                                    geminiSettingsStore = geminiSettingsStore,
                                    companionStore = companionStore,
                                    onOpenBook = { openedBook = it }
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun HomeTabContent(
    activeTab: HomeTab,
    mainViewModel: MainViewModel,
    geminiSettingsStore: GeminiSettingsStore,
    companionStore: BookCompanionStore,
    onOpenBook: (BookRecord) -> Unit
) {
    when (activeTab) {
        HomeTab.LIBRARY -> LibraryScreen(
            viewModel = mainViewModel,
            onOpenBook = onOpenBook
        )
        HomeTab.VOCABULARY -> VocabularyScreen(viewModel = mainViewModel)
        HomeTab.QUOTES -> QuotesScreen(
            viewModel = mainViewModel,
            onJumpToAnnotation = { book, ch, p ->
                onOpenBook(
                    book.copy(
                        currentChapterIndex = ch.toLong(),
                        currentParagraphIndex = p.toLong()
                    )
                )
            }
        )
        HomeTab.PROFILE -> ProfileScreen(
            viewModel = mainViewModel,
            geminiSettingsStore = geminiSettingsStore,
            companionStore = companionStore
        )
    }
}
