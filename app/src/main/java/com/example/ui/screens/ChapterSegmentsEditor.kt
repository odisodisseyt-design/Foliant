package com.example.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.engine.ChapterSegmentMeta

/**
 * Expandable paragraph list inside a saved chapter row allowing users to listen
 * to individual segments and regenerate just one paragraph with optional pronunciation tweaks
 * (e.g. "ё" or punctuation) without altering the original book file.
 */
@Composable
fun ChapterSegmentsEditor(
    bookId: String,
    chapterIndex: Int,
    segments: List<ChapterSegmentMeta>,
    regeneratingSegmentKey: String?,
    playingSegmentKey: String?,
    onPlaySegment: (segmentIndex: Int) -> Unit,
    onRegenerateSegment: (segmentIndex: Int, pronunciationText: String) -> Unit,
    modifier: Modifier = Modifier
) {
    var editingSegment by remember { mutableStateOf<ChapterSegmentMeta?>(null) }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        if (segments.isEmpty()) {
            Text(
                text = "Для этой главы пока не сохранены отдельные сегменты. Переозвучьте главу один раз, чтобы включать поабзацную правку.",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(vertical = 4.dp)
            )
        } else {
            segments.forEach { seg ->
                val segKey = "${bookId}_${chapterIndex}_${seg.segmentIndex}"
                val isRegenerating = regeneratingSegmentKey == segKey
                val isPlaying = playingSegmentKey == segKey
                val displayText = seg.pronunciationOverride.ifBlank { seg.text }.ifBlank { "Фрагмент ${seg.segmentIndex + 1}" }

                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 10.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Text(
                                    text = "№${seg.segmentIndex + 1}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.primary
                                )
                                if (seg.pronunciationOverride.isNotBlank()) {
                                    Text(
                                        text = "правки произношения",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.secondary
                                    )
                                }
                            }
                            Text(
                                text = displayText,
                                style = MaterialTheme.typography.bodySmall,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }

                        IconButton(
                            onClick = { onPlaySegment(seg.segmentIndex) },
                            enabled = !isRegenerating,
                            modifier = Modifier.testTag("play_seg_${chapterIndex}_${seg.segmentIndex}")
                        ) {
                            Icon(
                                imageVector = if (isPlaying) Icons.Rounded.Stop else Icons.Rounded.PlayArrow,
                                contentDescription = if (isPlaying) "Остановить абзац" else "Прослушать абзац",
                                modifier = Modifier.size(18.dp)
                            )
                        }

                        IconButton(
                            onClick = { editingSegment = seg },
                            enabled = regeneratingSegmentKey == null,
                            modifier = Modifier.testTag("regen_seg_${chapterIndex}_${seg.segmentIndex}")
                        ) {
                            if (isRegenerating) {
                                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                            } else {
                                Icon(
                                    imageVector = Icons.Rounded.Refresh,
                                    contentDescription = "Переозвучить абзац",
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    val target = editingSegment
    if (target != null) {
        var pronunciationDraft by remember(target) {
            mutableStateOf(target.pronunciationOverride.ifBlank { target.text })
        }
        AlertDialog(
            onDismissRequest = { editingSegment = null },
            title = { Text("Переозвучить абзац ${target.segmentIndex + 1}") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "Поправьте текст для произношения (например, добавьте «ё», запятую или тире). Сама книга при этом не меняется — обновится только этот аудиофрагмент и пересоберётся файл главы.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    OutlinedTextField(
                        value = pronunciationDraft,
                        onValueChange = { pronunciationDraft = it },
                        label = { Text("Текст для произношения") },
                        minLines = 3,
                        maxLines = 6,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("seg_pronunciation_input")
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val cleaned = pronunciationDraft.trim()
                        editingSegment = null
                        onRegenerateSegment(target.segmentIndex, cleaned)
                    },
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("confirm_regen_segment_button")
                ) {
                    Text("Переозвучить")
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { editingSegment = null },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text("Отмена")
                }
            }
        )
    }
}
