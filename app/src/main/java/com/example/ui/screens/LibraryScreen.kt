package com.example.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoStories
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.MenuBook
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Sort
import androidx.compose.material.icons.rounded.Translate
import androidx.compose.material.icons.rounded.ViewAgenda
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.data.AiCompanionService
import com.example.data.BookFormat
import com.example.data.BookOpenAction
import com.example.data.BookRecord
import com.example.data.BookStatus
import com.example.data.GeminiSettingsStore
import com.example.engine.ChapterAudioManager
import com.example.engine.TtsController
import com.example.ui.components.BookCoverArt
import com.example.ui.state.UiState
import com.example.ui.theme.LiterataFontFamily
import com.example.ui.viewmodel.LibraryFilter
import com.example.ui.viewmodel.LibrarySort
import com.example.ui.viewmodel.MainViewModel
import kotlin.math.roundToInt

private val SUPPORTED_MIME_TYPES = arrayOf(
    "application/epub+zip",
    "application/pdf",
    "text/plain",
    "text/markdown",
    "application/xml",
    "text/xml",
    "application/x-fictionbook+xml",
    "application/zip",
    "application/x-zip-compressed",
    "application/octet-stream",
    "*/*"
)

@Composable
fun LibraryScreen(
    viewModel: MainViewModel,
    onOpenBook: (BookRecord) -> Unit,
    modifier: Modifier = Modifier,
    geminiSettingsStore: GeminiSettingsStore? = null,
    companionService: AiCompanionService? = null,
    chapterAudioManager: ChapterAudioManager? = null,
    ttsController: TtsController? = null,
    onOpenBookWithAction: ((BookRecord, BookOpenAction) -> Unit)? = null
) {
    val booksUiState by viewModel.booksState.collectAsState()
    val selectedFilter by viewModel.selectedFilter.collectAsState()
    val selectedFormat by viewModel.selectedFormat.collectAsState()
    val selectedSort by viewModel.selectedSort.collectAsState()
    val searchQuery by viewModel.searchQuery.collectAsState()
    val isGrid by viewModel.gridView.collectAsState()
    val isImporting by viewModel.importing.collectAsState()
    val pendingZip by viewModel.pendingZip.collectAsState()

    var showSearch by remember { mutableStateOf(false) }
    var showSortMenu by remember { mutableStateOf(false) }
    var relinkTarget by remember { mutableStateOf<BookRecord?>(null) }
    var deleteTarget by remember { mutableStateOf<BookRecord?>(null) }
    var audioSheetBook by remember { mutableStateOf<BookRecord?>(null) }

    val openAudioForBook: (BookRecord) -> Unit = { book ->
        val hasLocal = viewModel.bookStorage.getBookFile(book.localFileName) != null
        if (!hasLocal) {
            relinkTarget = book
        } else if (
            geminiSettingsStore != null &&
            companionService != null &&
            chapterAudioManager != null &&
            ttsController != null
        ) {
            audioSheetBook = book
        } else if (onOpenBookWithAction != null) {
            onOpenBookWithAction(book, BookOpenAction.OPEN_AUDIO)
        } else {
            onOpenBook(book)
        }
    }

    val openTranslateForBook: (BookRecord) -> Unit = { book ->
        val hasLocal = viewModel.bookStorage.getBookFile(book.localFileName) != null
        if (!hasLocal) {
            relinkTarget = book
        } else if (onOpenBookWithAction != null) {
            onOpenBookWithAction(book, BookOpenAction.TRANSLATE_ALL)
        } else {
            onOpenBook(book)
        }
    }

    val multiImportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (uris.isNotEmpty()) {
            viewModel.importBooksFromUris(uris)
        }
    }

    val relinkLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        val target = relinkTarget
        relinkTarget = null
        if (uri != null && target != null) {
            viewModel.relinkLocalFileForBook(target, uri) { updated -> onOpenBook(updated) }
        }
    }

    val allBooks = (booksUiState as? UiState.Success)?.data.orEmpty()
    val heroBook by remember(allBooks) {
        derivedStateOf {
            allBooks.firstOrNull { it.progressPercent > 0.5 && it.progressPercent < 99.0 }
                ?: allBooks.firstOrNull()
        }
    }

    val filteredBooks by remember(allBooks, selectedFilter, selectedFormat, selectedSort, searchQuery) {
        derivedStateOf {
            allBooks.asSequence()
                .filter { book ->
                    when (selectedFilter) {
                        LibraryFilter.ALL -> true
                        LibraryFilter.READING -> book.bookStatus == BookStatus.READING
                        LibraryFilter.FAVORITES -> book.favorite
                        LibraryFilter.FINISHED -> book.bookStatus == BookStatus.FINISHED
                    }
                }
                .filter { book -> selectedFormat == null || book.bookFormat == selectedFormat }
                .filter { book ->
                    val q = searchQuery.trim()
                    q.isEmpty() ||
                        book.title.contains(q, ignoreCase = true) ||
                        book.author.contains(q, ignoreCase = true)
                }
                .let { seq ->
                    when (selectedSort) {
                        LibrarySort.RECENT -> seq.sortedByDescending { it.lastOpenedAt ?: it.updatedAt ?: 0L }
                        LibrarySort.TITLE -> seq.sortedBy { it.title.lowercase() }
                        LibrarySort.AUTHOR -> seq.sortedBy { it.author.lowercase() }
                        LibrarySort.PROGRESS -> seq.sortedByDescending { it.progressPercent }
                    }
                }
                .toList()
        }
    }

    Box(modifier = modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 960.dp)
                .align(Alignment.TopCenter)
        ) {
            // Top editorial header
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 20.dp, end = 8.dp, top = 14.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Полка",
                        fontFamily = LiterataFontFamily,
                        fontSize = 30.sp,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.onBackground
                    )
                    if (allBooks.isNotEmpty()) {
                        Text(
                            text = "${allBooks.size} ${pluralBooks(allBooks.size)} в библиотеке",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                IconButton(
                    onClick = { showSearch = !showSearch; if (!showSearch) viewModel.setSearchQuery("") },
                    modifier = Modifier.testTag("library_search_toggle")
                ) {
                    Icon(
                        imageVector = if (showSearch) Icons.Rounded.Close else Icons.Rounded.Search,
                        contentDescription = "Поиск по полке"
                    )
                }
                Box {
                    IconButton(
                        onClick = { showSortMenu = true },
                        modifier = Modifier.testTag("library_sort_button")
                    ) {
                        Icon(Icons.Rounded.Sort, contentDescription = "Сортировка")
                    }
                    DropdownMenu(expanded = showSortMenu, onDismissRequest = { showSortMenu = false }) {
                        LibrarySort.entries.forEach { sort ->
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        text = sort.label,
                                        fontWeight = if (sort == selectedSort) FontWeight.SemiBold else FontWeight.Normal,
                                        color = if (sort == selectedSort) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
                                    )
                                },
                                onClick = {
                                    viewModel.setSort(sort)
                                    showSortMenu = false
                                }
                            )
                        }
                    }
                }
                IconButton(
                    onClick = { viewModel.toggleGridView() },
                    modifier = Modifier.testTag("library_view_toggle")
                ) {
                    Icon(
                        imageVector = if (isGrid) Icons.Rounded.ViewAgenda else Icons.Rounded.GridView,
                        contentDescription = if (isGrid) "Показать списком" else "Показать сеткой"
                    )
                }
            }

            AnimatedVisibility(visible = showSearch) {
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { viewModel.setSearchQuery(it) },
                    placeholder = { Text("Название книги или автор…") },
                    singleLine = true,
                    shape = RoundedCornerShape(16.dp),
                    leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
                    trailingIcon = {
                        if (searchQuery.isNotEmpty()) {
                            IconButton(onClick = { viewModel.setSearchQuery("") }) {
                                Icon(Icons.Rounded.Close, contentDescription = "Очистить")
                            }
                        }
                    },
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
                        unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                        unfocusedBorderColor = MaterialTheme.colorScheme.outlineVariant
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 6.dp)
                        .testTag("library_search_input")
                )
            }

            when (val state = booksUiState) {
                UiState.Loading -> {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
                    }
                }
                is UiState.Error -> {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(32.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center
                    ) {
                        Icon(
                            Icons.Rounded.CloudOff,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.error,
                            modifier = Modifier.size(48.dp)
                        )
                        Spacer(Modifier.height(12.dp))
                        Text(state.message, textAlign = TextAlign.Center)
                    }
                }
                is UiState.Success -> {
                    if (allBooks.isEmpty()) {
                        EmptyLibraryState(
                            isImporting = isImporting,
                            onImport = { multiImportLauncher.launch(SUPPORTED_MIME_TYPES) },
                            onOpenGuide = { viewModel.openOrCreateWelcomeGuide(onOpenBook) }
                        )
                    } else {
                        // Filter chips
                        LazyRow(
                            contentPadding = PaddingValues(horizontal = 20.dp, vertical = 6.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            items(LibraryFilter.entries) { filter ->
                                FilterChip(
                                    selected = selectedFilter == filter,
                                    onClick = { viewModel.setFilter(filter) },
                                    label = { Text(filter.label) },
                                    colors = FilterChipDefaults.filterChipColors(
                                        selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                                        selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer
                                    ),
                                    modifier = Modifier.testTag("filter_chip_${filter.name.lowercase()}")
                                )
                            }
                            items(BookFormat.entries) { fmt ->
                                FilterChip(
                                    selected = selectedFormat == fmt,
                                    onClick = {
                                        viewModel.setFormatFilter(if (selectedFormat == fmt) null else fmt)
                                    },
                                    label = { Text(fmt.label) }
                                )
                            }
                        }

                        if (filteredBooks.isEmpty()) {
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(32.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = "По выбранным фильтрам ничего не найдено.",
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    textAlign = TextAlign.Center
                                )
                            }
                        } else if (isGrid) {
                            LazyVerticalGrid(
                                columns = GridCells.Adaptive(minSize = 148.dp),
                                contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 104.dp),
                                horizontalArrangement = Arrangement.spacedBy(14.dp),
                                verticalArrangement = Arrangement.spacedBy(18.dp),
                                modifier = Modifier.fillMaxSize()
                            ) {
                                if (heroBook != null && selectedFilter == LibraryFilter.ALL && selectedFormat == null && searchQuery.isBlank()) {
                                    item(span = { GridItemSpan(maxLineSpan) }) {
                                        val hb = heroBook!!
                                        val hasLocal = viewModel.bookStorage.getBookFile(hb.localFileName) != null
                                        HeroReadingCard(
                                            book = hb,
                                            coverFile = viewModel.bookStorage.getCoverFile(hb.id),
                                            hasLocalFile = hasLocal,
                                            onOpen = {
                                                if (hasLocal) onOpenBook(hb)
                                                else {
                                                    relinkTarget = hb
                                                    relinkLauncher.launch(SUPPORTED_MIME_TYPES)
                                                }
                                            },
                                            onAudio = {
                                                if (hasLocal) openAudioForBook(hb)
                                                else {
                                                    relinkTarget = hb
                                                    relinkLauncher.launch(SUPPORTED_MIME_TYPES)
                                                }
                                            },
                                            onTranslate = {
                                                if (hasLocal) openTranslateForBook(hb)
                                                else {
                                                    relinkTarget = hb
                                                    relinkLauncher.launch(SUPPORTED_MIME_TYPES)
                                                }
                                            }
                                        )
                                    }
                                }
                                items(filteredBooks, key = { it.id }) { book ->
                                    val hasLocal = viewModel.bookStorage.getBookFile(book.localFileName) != null
                                    BookGridCard(
                                        book = book,
                                        coverFile = viewModel.bookStorage.getCoverFile(book.id),
                                        hasLocalFile = hasLocal,
                                        onOpen = {
                                            if (hasLocal) onOpenBook(book)
                                            else {
                                                relinkTarget = book
                                                relinkLauncher.launch(SUPPORTED_MIME_TYPES)
                                            }
                                        },
                                        onAudio = {
                                            if (hasLocal) openAudioForBook(book)
                                            else {
                                                relinkTarget = book
                                                relinkLauncher.launch(SUPPORTED_MIME_TYPES)
                                            }
                                        },
                                        onTranslate = {
                                            if (hasLocal) openTranslateForBook(book)
                                            else {
                                                relinkTarget = book
                                                relinkLauncher.launch(SUPPORTED_MIME_TYPES)
                                            }
                                        },
                                        onToggleFav = { viewModel.toggleFavorite(book) },
                                        onDelete = { deleteTarget = book },
                                        onRelink = {
                                            relinkTarget = book
                                            relinkLauncher.launch(SUPPORTED_MIME_TYPES)
                                        }
                                    )
                                }
                            }
                        } else {
                            LazyColumn(
                                contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 104.dp),
                                verticalArrangement = Arrangement.spacedBy(12.dp),
                                modifier = Modifier.fillMaxSize()
                            ) {
                                if (heroBook != null && selectedFilter == LibraryFilter.ALL && selectedFormat == null && searchQuery.isBlank()) {
                                    item {
                                        val hb = heroBook!!
                                        val hasLocal = viewModel.bookStorage.getBookFile(hb.localFileName) != null
                                        HeroReadingCard(
                                            book = hb,
                                            coverFile = viewModel.bookStorage.getCoverFile(hb.id),
                                            hasLocalFile = hasLocal,
                                            onOpen = {
                                                if (hasLocal) onOpenBook(hb)
                                                else {
                                                    relinkTarget = hb
                                                    relinkLauncher.launch(SUPPORTED_MIME_TYPES)
                                                }
                                            },
                                            onAudio = {
                                                if (hasLocal) openAudioForBook(hb)
                                                else {
                                                    relinkTarget = hb
                                                    relinkLauncher.launch(SUPPORTED_MIME_TYPES)
                                                }
                                            },
                                            onTranslate = {
                                                if (hasLocal) openTranslateForBook(hb)
                                                else {
                                                    relinkTarget = hb
                                                    relinkLauncher.launch(SUPPORTED_MIME_TYPES)
                                                }
                                            }
                                        )
                                    }
                                }
                                items(filteredBooks, key = { it.id }) { book ->
                                    val hasLocal = viewModel.bookStorage.getBookFile(book.localFileName) != null
                                    BookListRow(
                                        book = book,
                                        coverFile = viewModel.bookStorage.getCoverFile(book.id),
                                        hasLocalFile = hasLocal,
                                        onOpen = {
                                            if (hasLocal) onOpenBook(book)
                                            else {
                                                relinkTarget = book
                                                relinkLauncher.launch(SUPPORTED_MIME_TYPES)
                                            }
                                        },
                                        onAudio = {
                                            if (hasLocal) openAudioForBook(book)
                                            else {
                                                relinkTarget = book
                                                relinkLauncher.launch(SUPPORTED_MIME_TYPES)
                                            }
                                        },
                                        onTranslate = {
                                            if (hasLocal) openTranslateForBook(book)
                                            else {
                                                relinkTarget = book
                                                relinkLauncher.launch(SUPPORTED_MIME_TYPES)
                                            }
                                        },
                                        onToggleFav = { viewModel.toggleFavorite(book) },
                                        onDelete = { deleteTarget = book }
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        // Import FAB
        if (allBooks.isNotEmpty()) {
            ExtendedFloatingActionButton(
                onClick = { if (!isImporting) multiImportLauncher.launch(SUPPORTED_MIME_TYPES) },
                icon = {
                    if (isImporting) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                    else Icon(Icons.Rounded.Add, contentDescription = null)
                },
                text = { Text(if (isImporting) "Импорт…" else "Добавить книгу") },
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary,
                shape = RoundedCornerShape(18.dp),
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(end = 20.dp, bottom = 18.dp)
                    .testTag("import_book_fab")
            )
        }
    }

    // ZIP multi-book picker dialog
    pendingZip?.let { zip ->
        val selected = remember(zip) { mutableStateListOf(*zip.candidates.toTypedArray()) }
        AlertDialog(
            onDismissRequest = { viewModel.dismissPendingZip() },
            title = { Text("Книги в ZIP-архиве", fontFamily = LiterataFontFamily) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "Выберите, какие книги добавить на полку:",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    zip.candidates.forEach { candidate ->
                        val checked = candidate in selected
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .clickable {
                                    if (checked) selected.remove(candidate) else selected.add(candidate)
                                }
                                .padding(vertical = 4.dp)
                        ) {
                            Checkbox(
                                checked = checked,
                                onCheckedChange = {
                                    if (it) selected.add(candidate) else selected.remove(candidate)
                                }
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(candidate.displayName, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(
                                    candidate.format.label,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = { viewModel.importSelectedFromZip(selected.toList()) },
                    enabled = selected.isNotEmpty()
                ) {
                    Text("Добавить (${selected.size})")
                }
            },
            dismissButton = {
                TextButton(onClick = { viewModel.dismissPendingZip() }) {
                    Text("Отмена")
                }
            }
        )
    }

    // Chapter-by-chapter audio & operator selector sheet
    val activeAudioBook = audioSheetBook
    if (
        activeAudioBook != null &&
        geminiSettingsStore != null &&
        companionService != null &&
        chapterAudioManager != null &&
        ttsController != null
    ) {
        ChapterAudioSheet(
            book = activeAudioBook,
            initialChapterIndex = activeAudioBook.currentChapterIndex.toInt().coerceAtLeast(0),
            geminiSettingsStore = geminiSettingsStore,
            companionService = companionService,
            chapterAudioManager = chapterAudioManager,
            ttsController = ttsController,
            bookStorage = viewModel.bookStorage,
            onShowMessage = { msg -> viewModel.showToast(msg) },
            onOpenBookAtChapter = { chapterIndex ->
                audioSheetBook = null
                onOpenBook(
                    activeAudioBook.copy(
                        currentChapterIndex = chapterIndex.toLong(),
                        currentParagraphIndex = 0L
                    )
                )
            },
            onDismiss = { audioSheetBook = null }
        )
    }

    // Delete confirmation
    deleteTarget?.let { book ->
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            title = { Text("Удалить книгу?", fontFamily = LiterataFontFamily) },
            text = {
                Text("«${book.title}» будет удалена с этого устройства и из облачного каталога. Сохранённые цитаты и слова останутся.")
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.deleteBook(book)
                        deleteTarget = null
                    }
                ) {
                    Text("Удалить")
                }
            },
            dismissButton = {
                TextButton(onClick = { deleteTarget = null }) { Text("Отмена") }
            }
        )
    }
}

@Composable
private fun EmptyLibraryState(
    isImporting: Boolean,
    onImport: () -> Unit,
    onOpenGuide: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Image(
            painter = painterResource(id = R.drawable.img_empty_library),
            contentDescription = "Стопка книг и чашка чая",
            contentScale = ContentScale.Crop,
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 320.dp)
                .height(210.dp)
                .clip(RoundedCornerShape(24.dp))
        )
        Spacer(Modifier.height(24.dp))
        Text(
            text = "Ваша полка пока пуста",
            fontFamily = LiterataFontFamily,
            fontSize = 24.sp,
            fontWeight = FontWeight.Medium,
            textAlign = TextAlign.Center
        )
        Spacer(Modifier.height(8.dp))
        Text(
            text = "Добавьте книги в форматах EPUB, FB2, TXT, Markdown, PDF или архив ZIP — или откройте короткое руководство, чтобы сразу проверить темы, озвучку и ИИ.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center
        )
        Spacer(Modifier.height(24.dp))
        Button(
            onClick = onImport,
            enabled = !isImporting,
            shape = RoundedCornerShape(16.dp),
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 320.dp)
                .height(52.dp)
                .testTag("empty_import_book_button")
        ) {
            if (isImporting) {
                CircularProgressIndicator(
                    Modifier.size(20.dp),
                    color = MaterialTheme.colorScheme.onPrimary,
                    strokeWidth = 2.dp
                )
            } else {
                Icon(Icons.Rounded.Add, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text("Импортировать книгу")
            }
        }
        Spacer(Modifier.height(10.dp))
        OutlinedButton(
            onClick = onOpenGuide,
            enabled = !isImporting,
            shape = RoundedCornerShape(16.dp),
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 320.dp)
                .height(50.dp)
                .testTag("open_welcome_guide_button")
        ) {
            Icon(Icons.Rounded.AutoStories, contentDescription = null)
            Spacer(Modifier.width(8.dp))
            Text("Открыть руководство читателя")
        }
    }
}

@Composable
private fun HeroReadingCard(
    book: BookRecord,
    coverFile: java.io.File?,
    hasLocalFile: Boolean,
    onOpen: () -> Unit,
    onAudio: () -> Unit,
    onTranslate: () -> Unit
) {
    val pct = book.progressPercent.roundToInt().coerceIn(0, 100)
    Surface(
        shape = RoundedCornerShape(22.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        tonalElevation = 1.dp,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onOpen)
            .testTag("hero_reading_card")
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                BookCoverArt(
                    book = book,
                    coverFile = coverFile,
                    modifier = Modifier.width(82.dp)
                )
                Spacer(Modifier.width(16.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = if (pct > 0) "ПРОДОЛЖИТЬ ЧТЕНИЕ" else "НАЧАТЬ ЧТЕНИЕ",
                        style = MaterialTheme.typography.labelSmall.copy(
                            color = MaterialTheme.colorScheme.primary,
                            letterSpacing = 1.sp
                        )
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = book.title,
                        fontFamily = LiterataFontFamily,
                        fontSize = 19.sp,
                        lineHeight = 23.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (book.author.isNotBlank()) {
                        Text(
                            text = book.author,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Spacer(Modifier.height(12.dp))
                    LinearProgressIndicator(
                        progress = { (book.progressPercent / 100.0).toFloat().coerceIn(0f, 1f) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(5.dp)
                            .clip(RoundedCornerShape(4.dp)),
                        color = MaterialTheme.colorScheme.primary,
                        trackColor = MaterialTheme.colorScheme.outlineVariant
                    )
                    Spacer(Modifier.height(6.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = if (hasLocalFile) "$pct% • гл. ${book.currentChapterIndex + 1} из ${book.totalChapters}"
                            else "Привяжите файл книги",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (hasLocalFile) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.primary
                        )
                        Icon(
                            imageVector = if (hasLocalFile) Icons.Rounded.MenuBook else Icons.Rounded.Link,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }
            }
            Spacer(Modifier.height(10.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = onAudio,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .testTag("hero_book_audio_btn")
                ) {
                    Icon(
                        Icons.Rounded.Headphones,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(Modifier.width(6.dp))
                    Text("Озвучить", maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                OutlinedButton(
                    onClick = onTranslate,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .testTag("hero_book_translate_btn")
                ) {
                    Icon(
                        Icons.Rounded.Translate,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(Modifier.width(6.dp))
                    Text("Перевести", maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

@Composable
private fun BookGridCard(
    book: BookRecord,
    coverFile: java.io.File?,
    hasLocalFile: Boolean,
    onOpen: () -> Unit,
    onAudio: () -> Unit,
    onTranslate: () -> Unit,
    onToggleFav: () -> Unit,
    onDelete: () -> Unit,
    onRelink: () -> Unit
) {
    var menuOpen by remember { mutableStateOf(false) }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onOpen)
            .testTag("book_card_${book.id}")
    ) {
        Box(modifier = Modifier.fillMaxWidth()) {
            BookCoverArt(
                book = book,
                coverFile = coverFile,
                modifier = Modifier.fillMaxWidth()
            )
            if (!hasLocalFile) {
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(6.dp)
                ) {
                    Icon(
                        Icons.Rounded.Link,
                        contentDescription = "Нужно привязать файл",
                        tint = MaterialTheme.colorScheme.onPrimary,
                        modifier = Modifier
                            .padding(4.dp)
                            .size(14.dp)
                    )
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.Top
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = book.title,
                    fontFamily = LiterataFontFamily,
                    fontSize = 14.sp,
                    lineHeight = 18.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                if (book.author.isNotBlank()) {
                    Text(
                        text = book.author,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            Box {
                IconButton(onClick = { menuOpen = true }) {
                    Icon(
                        Icons.Rounded.MoreVert,
                        contentDescription = "Действия",
                        modifier = Modifier.size(18.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                    DropdownMenuItem(
                        leadingIcon = { Icon(Icons.Rounded.Headphones, contentDescription = null) },
                        text = { Text("Озвучить по главам") },
                        onClick = { menuOpen = false; onAudio() }
                    )
                    DropdownMenuItem(
                        leadingIcon = { Icon(Icons.Rounded.Translate, contentDescription = null) },
                        text = { Text("Перевести книгу") },
                        onClick = { menuOpen = false; onTranslate() }
                    )
                    DropdownMenuItem(
                        leadingIcon = {
                            Icon(
                                if (book.favorite) Icons.Rounded.Favorite else Icons.Outlined.FavoriteBorder,
                                contentDescription = null
                            )
                        },
                        text = { Text(if (book.favorite) "Убрать из избранного" else "В избранное") },
                        onClick = { menuOpen = false; onToggleFav() }
                    )
                    if (!hasLocalFile) {
                        DropdownMenuItem(
                            leadingIcon = { Icon(Icons.Rounded.Link, contentDescription = null) },
                            text = { Text("Привязать файл") },
                            onClick = { menuOpen = false; onRelink() }
                        )
                    }
                    DropdownMenuItem(
                        leadingIcon = { Icon(Icons.Rounded.DeleteOutline, contentDescription = null) },
                        text = { Text("Удалить") },
                        onClick = { menuOpen = false; onDelete() }
                    )
                }
            }
        }
        Spacer(Modifier.height(4.dp))
        LinearProgressIndicator(
            progress = { (book.progressPercent / 100.0).toFloat().coerceIn(0f, 1f) },
            modifier = Modifier
                .fillMaxWidth()
                .height(3.dp)
                .clip(RoundedCornerShape(2.dp)),
            color = MaterialTheme.colorScheme.primary,
            trackColor = MaterialTheme.colorScheme.outlineVariant
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = "${book.progressPercent.roundToInt()}%",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f)
            )
            IconButton(
                onClick = onAudio,
                modifier = Modifier.testTag("book_audio_btn_${book.id}")
            ) {
                Icon(
                    Icons.Rounded.Headphones,
                    contentDescription = "Озвучить книгу",
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(18.dp)
                )
            }
            IconButton(
                onClick = onTranslate,
                modifier = Modifier.testTag("book_translate_btn_${book.id}")
            ) {
                Icon(
                    Icons.Rounded.Translate,
                    contentDescription = "Перевести книгу",
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(18.dp)
                )
            }
        }
    }
}

@Composable
private fun BookListRow(
    book: BookRecord,
    coverFile: java.io.File?,
    hasLocalFile: Boolean,
    onOpen: () -> Unit,
    onAudio: () -> Unit,
    onTranslate: () -> Unit,
    onToggleFav: () -> Unit,
    onDelete: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onOpen)
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                BookCoverArt(
                    book = book,
                    coverFile = coverFile,
                    modifier = Modifier.width(56.dp)
                )
                Spacer(Modifier.width(14.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = book.title,
                        fontFamily = LiterataFontFamily,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = book.author.ifBlank { book.bookFormat.label },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(Modifier.height(6.dp))
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        LinearProgressIndicator(
                            progress = { (book.progressPercent / 100.0).toFloat().coerceIn(0f, 1f) },
                            modifier = Modifier
                                .weight(1f)
                                .height(4.dp)
                                .clip(RoundedCornerShape(2.dp)),
                            color = MaterialTheme.colorScheme.primary,
                            trackColor = MaterialTheme.colorScheme.outlineVariant
                        )
                        Text(
                            text = if (hasLocalFile) "${book.progressPercent.roundToInt()}%" else "Нет файла",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (hasLocalFile) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.primary
                        )
                    }
                }
                IconButton(onClick = onToggleFav) {
                    Icon(
                        imageVector = if (book.favorite) Icons.Rounded.Favorite else Icons.Outlined.FavoriteBorder,
                        contentDescription = "Избранное",
                        tint = if (book.favorite) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                IconButton(onClick = onDelete) {
                    Icon(
                        Icons.Rounded.DeleteOutline,
                        contentDescription = "Удалить",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            Spacer(Modifier.height(4.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                TextButton(
                    onClick = onAudio,
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .testTag("book_audio_btn_${book.id}")
                ) {
                    Icon(
                        Icons.Rounded.Headphones,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(Modifier.width(6.dp))
                    Text("Озвучить", maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                TextButton(
                    onClick = onTranslate,
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .testTag("book_translate_btn_${book.id}")
                ) {
                    Icon(
                        Icons.Rounded.Translate,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(Modifier.width(6.dp))
                    Text("Перевести", maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

private fun pluralBooks(count: Int): String {
    val mod100 = count % 100
    val mod10 = count % 10
    return when {
        mod100 in 11..19 -> "книг"
        mod10 == 1 -> "книга"
        mod10 in 2..4 -> "книги"
        else -> "книг"
    }
}
