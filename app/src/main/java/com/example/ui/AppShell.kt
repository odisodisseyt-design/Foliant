package com.example.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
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
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.credentials.CredentialManager
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.example.core.attemptAutoSignIn
import com.example.core.isFirebaseAvailable
import com.example.core.onGoogleSignInClicked
import com.example.core.signOutGoogle
import com.example.data.AiAssistantRepository
import com.example.data.AiCompanionService
import com.example.data.BookCompanionStore
import com.example.data.BookOpenAction
import com.example.data.BookRecord
import com.example.data.CloudFoliantRepository
import com.example.data.FoliantDataSource
import com.example.data.GeminiSettingsStore
import com.example.data.LOCAL_USER_ID
import com.example.data.LocalFoliantRepository
import com.example.engine.BookStorage
import com.example.engine.ChapterAudioManager
import com.example.engine.GitHubUpdateManager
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
import com.google.firebase.Firebase
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.auth.auth
import kotlinx.coroutines.launch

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

data class CloudAccountState(
    val firebaseAvailable: Boolean = false,
    val isSignedIn: Boolean = false,
    val displayName: String? = null,
    val email: String? = null,
    val isSigningIn: Boolean = false,
    val isSyncing: Boolean = false,
    val errorMessage: String? = null
)

@Composable
fun FoliantAppRoot() {
    val hostContext = LocalContext.current
    val appContext = hostContext.applicationContext
    val scope = rememberCoroutineScope()

    val firebaseAvailable = remember(appContext) { isFirebaseAvailable(appContext) }
    val credentialManager = remember(hostContext) { CredentialManager.create(hostContext) }

    var currentUser by remember(firebaseAvailable) {
        mutableStateOf<FirebaseUser?>(
            if (firebaseAvailable) runCatching { Firebase.auth.currentUser }.getOrNull() else null
        )
    }
    var isSigningIn by remember { mutableStateOf(false) }
    var isSyncing by remember { mutableStateOf(false) }
    var authError by remember { mutableStateOf<String?>(null) }
    var pendingCloudMessage by remember { mutableStateOf<String?>(null) }

    if (firebaseAvailable) {
        DisposableEffect(Unit) {
            val auth = Firebase.auth
            val listener = FirebaseAuth.AuthStateListener { a ->
                currentUser = a.currentUser
            }
            auth.addAuthStateListener(listener)
            onDispose { auth.removeAuthStateListener(listener) }
        }

        // Silent voluntary check for an already authorized account; never blocks app usage
        LaunchedEffect(Unit) {
            if (currentUser == null) {
                attemptAutoSignIn(
                    context = hostContext,
                    credentialManager = credentialManager,
                    scope = scope,
                    onAuthSuccess = {
                        currentUser = runCatching { Firebase.auth.currentUser }.getOrNull()
                    }
                )
            }
        }
    }

    val localRepository = remember(appContext) { LocalFoliantRepository(appContext) }
    val cloudRepository = remember(appContext, firebaseAvailable) {
        if (firebaseAvailable) {
            runCatching { CloudFoliantRepository(appContext) }.getOrNull()
        } else {
            null
        }
    }

    val geminiSettingsStore = remember(appContext) { GeminiSettingsStore(appContext) }
    val companionStore = remember(appContext) { BookCompanionStore(appContext) }
    val aiRepository = remember(geminiSettingsStore, appContext) {
        AiAssistantRepository(geminiSettingsStore, appContext)
    }
    val companionService = remember(geminiSettingsStore, appContext) {
        AiCompanionService(geminiSettingsStore, appContext)
    }
    val bookStorage = remember(appContext) { BookStorage(appContext) }
    val ttsController = remember(appContext, geminiSettingsStore, companionService, companionStore) {
        TtsController(
            context = appContext,
            settingsStore = geminiSettingsStore,
            companionService = companionService,
            companionStore = companionStore
        )
    }
    val chapterAudioManager = remember(appContext, geminiSettingsStore, companionService, companionStore) {
        ChapterAudioManager(
            context = appContext,
            settingsStore = geminiSettingsStore,
            companionService = companionService,
            companionStore = companionStore
        )
    }
    val updateManager = remember(appContext) { GitHubUpdateManager(appContext) }

    DisposableEffect(ttsController, chapterAudioManager, updateManager) {
        onDispose {
            updateManager.release()
            chapterAudioManager.release()
            ttsController.release()
        }
    }

    val activeUid = currentUser?.uid?.takeIf { it.isNotBlank() && cloudRepository != null } ?: LOCAL_USER_ID
    val activeRepository: FoliantDataSource = if (activeUid != LOCAL_USER_ID && cloudRepository != null) {
        cloudRepository
    } else {
        localRepository
    }

    val accountState = CloudAccountState(
        firebaseAvailable = firebaseAvailable && cloudRepository != null,
        isSignedIn = activeUid != LOCAL_USER_ID,
        displayName = currentUser?.displayName,
        email = currentUser?.email,
        isSigningIn = isSigningIn,
        isSyncing = isSyncing,
        errorMessage = authError
    )

    val performSync: () -> Unit = {
        val repo = cloudRepository
        if (repo != null && currentUser != null && !isSyncing) {
            scope.launch {
                isSyncing = true
                authError = null
                val res = repo.syncLocalSnapshotToCloud(localRepository.currentSnapshot())
                isSyncing = false
                res.onSuccess { count ->
                    pendingCloudMessage = if (count > 0) {
                        "Синхронизировано с облаком новых записей: $count."
                    } else {
                        "Данные уже синхронизированы с облаком."
                    }
                }.onFailure { err ->
                    authError = err.localizedMessage ?: "Не удалось синхронизировать данные."
                }
            }
        }
    }

    val onGoogleSignIn: () -> Unit = {
        authError = null
        isSigningIn = true
        onGoogleSignInClicked(
            context = hostContext,
            credentialManager = credentialManager,
            scope = scope,
            onAuthSuccess = {
                isSigningIn = false
                currentUser = runCatching { Firebase.auth.currentUser }.getOrNull()
                pendingCloudMessage = "Вход через Google выполнен. Облачная синхронизация активна."
                performSync()
            },
            onAuthError = { msg ->
                isSigningIn = false
                authError = msg
            },
            onAuthCancelled = {
                isSigningIn = false
            }
        )
    }

    val onGoogleSignOut: () -> Unit = {
        signOutGoogle(
            credentialManager = credentialManager,
            scope = scope,
            onSignOutComplete = {
                currentUser = null
                authError = null
                pendingCloudMessage = "Вы перешли в локальный режим. Ваши данные на устройстве сохранены."
            }
        )
    }

    key(activeUid) {
        val mainViewModel: MainViewModel = viewModel(
            key = activeUid,
            factory = viewModelFactory {
                initializer {
                    MainViewModel(
                        uid = activeUid,
                        repository = activeRepository,
                        bookStorage = bookStorage
                    )
                }
            }
        )

        LaunchedEffect(pendingCloudMessage) {
            val msg = pendingCloudMessage ?: return@LaunchedEffect
            mainViewModel.showToast(msg)
            pendingCloudMessage = null
        }

        val settings by mainViewModel.settingsState.collectAsState()
        val annotationsState by mainViewModel.annotationsState.collectAsState()
        val toastMessage by mainViewModel.toastMessage.collectAsState()

        var activeTab by remember { mutableStateOf(HomeTab.LIBRARY) }
        var openedBook by remember { mutableStateOf<BookRecord?>(null) }
        var openAction by remember { mutableStateOf(BookOpenAction.READ) }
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
                    val readerKey = "${activeUid}_${book.id}_${book.currentChapterIndex}_${book.currentParagraphIndex}"
                    val readerViewModel: ReaderViewModel = viewModel(
                        key = readerKey,
                        factory = viewModelFactory {
                            initializer {
                                ReaderViewModel(
                                    book = book,
                                    repository = activeRepository,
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
                        onBack = {
                            openedBook = null
                            openAction = BookOpenAction.READ
                        },
                        openAction = openAction,
                        geminiSettingsStore = geminiSettingsStore,
                        companionService = companionService,
                        chapterAudioManager = chapterAudioManager,
                        bookStorage = bookStorage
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
                                            aiRepository = aiRepository,
                                            companionService = companionService,
                                            chapterAudioManager = chapterAudioManager,
                                            ttsController = ttsController,
                                            updateManager = updateManager,
                                            cloudAccount = accountState,
                                            onSignIn = onGoogleSignIn,
                                            onSignOut = onGoogleSignOut,
                                            onSyncNow = performSync,
                                            onOpenBook = {
                                                openAction = BookOpenAction.READ
                                                openedBook = it
                                            },
                                            onOpenBookWithAction = { book, action ->
                                                openAction = action
                                                openedBook = book
                                            }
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
                                        aiRepository = aiRepository,
                                        companionService = companionService,
                                        chapterAudioManager = chapterAudioManager,
                                        ttsController = ttsController,
                                        updateManager = updateManager,
                                        cloudAccount = accountState,
                                        onSignIn = onGoogleSignIn,
                                        onSignOut = onGoogleSignOut,
                                        onSyncNow = performSync,
                                        onOpenBook = {
                                            openAction = BookOpenAction.READ
                                            openedBook = it
                                        },
                                        onOpenBookWithAction = { book, action ->
                                            openAction = action
                                            openedBook = book
                                        }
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

@Composable
private fun HomeTabContent(
    activeTab: HomeTab,
    mainViewModel: MainViewModel,
    geminiSettingsStore: GeminiSettingsStore,
    companionStore: BookCompanionStore,
    aiRepository: AiAssistantRepository,
    companionService: AiCompanionService,
    chapterAudioManager: ChapterAudioManager,
    ttsController: TtsController,
    updateManager: GitHubUpdateManager,
    cloudAccount: CloudAccountState,
    onSignIn: () -> Unit,
    onSignOut: () -> Unit,
    onSyncNow: () -> Unit,
    onOpenBook: (BookRecord) -> Unit,
    onOpenBookWithAction: (BookRecord, BookOpenAction) -> Unit
) {
    when (activeTab) {
        HomeTab.LIBRARY -> LibraryScreen(
            viewModel = mainViewModel,
            onOpenBook = onOpenBook,
            geminiSettingsStore = geminiSettingsStore,
            companionService = companionService,
            chapterAudioManager = chapterAudioManager,
            ttsController = ttsController,
            onOpenBookWithAction = onOpenBookWithAction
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
            companionStore = companionStore,
            aiRepository = aiRepository,
            companionService = companionService,
            updateManager = updateManager,
            audiobookStore = chapterAudioManager.audiobookStore,
            cloudAccount = cloudAccount,
            onGoogleSignIn = onSignIn,
            onGoogleSignOut = onSignOut,
            onSyncNow = onSyncNow
        )
    }
}
