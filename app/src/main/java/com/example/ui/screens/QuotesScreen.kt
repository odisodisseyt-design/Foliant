package com.example.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bookmark
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.EditNote
import androidx.compose.material.icons.rounded.FormatQuote
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.AnnotationKind
import com.example.data.AnnotationRecord
import com.example.data.BookRecord
import com.example.data.HighlightColor
import com.example.ui.state.UiState
import com.example.ui.theme.LiterataFontFamily
import com.example.ui.theme.highlightPigment
import com.example.ui.theme.highlightSwatch
import com.example.ui.theme.isDarkTheme
import com.example.ui.viewmodel.MainViewModel

@Composable
fun QuotesScreen(
    viewModel: MainViewModel,
    onJumpToAnnotation: (BookRecord, Int, Int) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val annotationsState by viewModel.annotationsState.collectAsState()
    val booksState by viewModel.booksState.collectAsState()
    val settings by viewModel.settingsState.collectAsState()
    val isDark = settings.readerTheme.isDarkTheme()

    var kindFilter by remember { mutableStateOf<AnnotationKind?>(null) }
    var editingAnnotation by remember { mutableStateOf<AnnotationRecord?>(null) }

    val allAnnotations = (annotationsState as? UiState.Success)?.data.orEmpty()
    val allBooks = (booksState as? UiState.Success)?.data.orEmpty()
    val filtered by remember(allAnnotations, kindFilter) {
        derivedStateOf {
            allAnnotations.filter { kindFilter == null || it.annotationKind == kindFilter }
        }
    }

    Box(modifier = modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 820.dp)
                .align(Alignment.TopCenter)
        ) {
            Column(modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 14.dp, bottom = 6.dp)) {
                Text(
                    text = "Цитаты и заметки",
                    fontFamily = LiterataFontFamily,
                    fontSize = 30.sp,
                    fontWeight = FontWeight.Medium
                )
                Text(
                    text = if (allAnnotations.isEmpty()) "Выделения, закладки и ваши мысли по книгам"
                    else "Сохранено записей: ${allAnnotations.size}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            if (allAnnotations.isNotEmpty()) {
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 20.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    item {
                        FilterChip(
                            selected = kindFilter == null,
                            onClick = { kindFilter = null },
                            label = { Text("Все") }
                        )
                    }
                    items(AnnotationKind.entries) { kind ->
                        FilterChip(
                            selected = kindFilter == kind,
                            onClick = { kindFilter = if (kindFilter == kind) null else kind },
                            label = { Text(kind.label) }
                        )
                    }
                }
            }

            when (val ui = annotationsState) {
                UiState.Loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
                }
                is UiState.Error -> Box(Modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
                    Text(ui.message, textAlign = TextAlign.Center)
                }
                is UiState.Success -> {
                    if (allAnnotations.isEmpty()) {
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(32.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center
                        ) {
                            Icon(
                                Icons.Rounded.FormatQuote,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary.copy(alpha = 0.7f),
                                modifier = Modifier.size(56.dp)
                            )
                            Spacer(Modifier.height(14.dp))
                            Text(
                                text = "Пока нет цитат",
                                fontFamily = LiterataFontFamily,
                                fontSize = 22.sp
                            )
                            Spacer(Modifier.height(8.dp))
                            Text(
                                text = "Выделяйте любимые фразы маркером, добавляйте заметки или ставьте закладки во время чтения — всё хранится локально на вашем устройстве.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = TextAlign.Center
                            )
                        }
                    } else {
                        LazyColumn(
                            contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 28.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            items(filtered, key = { it.id }) { ann ->
                                val parentBook = allBooks.firstOrNull { it.id == ann.bookId }
                                QuoteCard(
                                    annotation = ann,
                                    isDark = isDark,
                                    onJump = {
                                        if (parentBook != null) {
                                            onJumpToAnnotation(
                                                parentBook,
                                                ann.chapterIndex.toInt(),
                                                ann.paragraphIndex.toInt()
                                            )
                                        } else {
                                            viewModel.showToast("Книга не найдена на полке.")
                                        }
                                    },
                                    onEdit = { editingAnnotation = ann },
                                    onCopy = {
                                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                        val text = "«${ann.quoteText}» — ${ann.bookTitle} (${ann.bookAuthor})"
                                        cm.setPrimaryClip(ClipData.newPlainText("Цитата", text))
                                        viewModel.showToast("Цитата скопирована.")
                                    },
                                    onShare = {
                                        val text = "«${ann.quoteText}»\n— ${ann.bookTitle}" +
                                            (if (ann.bookAuthor.isNotBlank()) ", ${ann.bookAuthor}" else "")
                                        val intent = Intent(Intent.ACTION_SEND).apply {
                                            type = "text/plain"
                                            putExtra(Intent.EXTRA_TEXT, text)
                                        }
                                        context.startActivity(Intent.createChooser(intent, "Поделиться цитатой"))
                                    },
                                    onDelete = { viewModel.deleteAnnotation(ann.id) }
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    editingAnnotation?.let { ann ->
        var noteText by remember(ann.id) { mutableStateOf(ann.noteText.orEmpty()) }
        var color by remember(ann.id) { mutableStateOf(ann.highlightColor) }
        AlertDialog(
            onDismissRequest = { editingAnnotation = null },
            title = { Text("Заметка к цитате", fontFamily = LiterataFontFamily) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(
                        "«${ann.quoteText.take(120)}»",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    OutlinedTextField(
                        value = noteText,
                        onValueChange = { noteText = it },
                        label = { Text("Ваша заметка") },
                        minLines = 3,
                        maxLines = 6,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        HighlightColor.entries.forEach { hc ->
                            Box(
                                modifier = Modifier
                                    .size(48.dp)
                                    .clip(CircleShape)
                                    .clickable { color = hc },
                                contentAlignment = Alignment.Center
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(30.dp)
                                        .clip(CircleShape)
                                        .background(highlightSwatch(hc))
                                        .let { m ->
                                            if (color == hc) m.padding(2.dp) else m
                                        }
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = {
                Button(onClick = {
                    viewModel.updateAnnotationNote(ann, noteText, color)
                    editingAnnotation = null
                }) { Text("Сохранить") }
            },
            dismissButton = {
                TextButton(onClick = { editingAnnotation = null }) { Text("Отмена") }
            }
        )
    }
}

@Composable
private fun QuoteCard(
    annotation: AnnotationRecord,
    isDark: Boolean,
    onJump: () -> Unit,
    onEdit: () -> Unit,
    onCopy: () -> Unit,
    onShare: () -> Unit,
    onDelete: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onJump)
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = when (annotation.annotationKind) {
                        AnnotationKind.BOOKMARK -> Icons.Rounded.Bookmark
                        AnnotationKind.NOTE -> Icons.Rounded.EditNote
                        AnnotationKind.HIGHLIGHT -> Icons.Rounded.FormatQuote
                    },
                    contentDescription = null,
                    tint = highlightSwatch(annotation.highlightColor),
                    modifier = Modifier.size(18.dp)
                )
                Text(
                    text = annotation.bookTitle,
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    text = annotation.chapterTitle.ifBlank { "Гл. ${annotation.chapterIndex + 1}" },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Spacer(Modifier.height(10.dp))
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(highlightPigment(annotation.highlightColor, isDark))
                    .padding(12.dp)
            ) {
                Text(
                    text = annotation.quoteText,
                    fontFamily = LiterataFontFamily,
                    fontSize = 15.sp,
                    lineHeight = 22.sp,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }
            if (!annotation.noteText.isNullOrBlank()) {
                Spacer(Modifier.height(8.dp))
                Text(
                    text = annotation.noteText.orEmpty(),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Spacer(Modifier.height(6.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End
            ) {
                IconButton(onClick = onEdit) {
                    Icon(Icons.Rounded.EditNote, contentDescription = "Редактировать заметку")
                }
                IconButton(onClick = onCopy) {
                    Icon(Icons.Rounded.ContentCopy, contentDescription = "Копировать")
                }
                IconButton(onClick = onShare) {
                    Icon(Icons.Rounded.Share, contentDescription = "Поделиться")
                }
                IconButton(onClick = onDelete) {
                    Icon(Icons.Rounded.DeleteOutline, contentDescription = "Удалить")
                }
            }
        }
    }
}
