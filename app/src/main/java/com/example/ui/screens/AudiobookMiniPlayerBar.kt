package com.example.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Forward10
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Replay10
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.engine.AUDIOBOOK_SLEEP_PRESETS_MIN
import com.example.engine.AUDIOBOOK_SPEED_PRESETS
import com.example.engine.AudiobookPlaybackService
import com.example.engine.AudiobookPlaybackState
import java.util.Locale
import kotlin.math.abs

/**
 * Compact background audiobook player controls (seek slider, +/-15s, prev/next chapter,
 * speed presets 0.75x–2.0x, and sleep timer with live countdown).
 * Reused inside ChapterAudioSheet and as a floating bar in ReaderScreen.
 */
@Composable
fun AudiobookMiniPlayerBar(
    playbackState: AudiobookPlaybackState,
    defaultExpanded: Boolean = false,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    var expanded by remember(defaultExpanded) { mutableStateOf(defaultExpanded) }

    Surface(
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.85f),
        tonalElevation = 4.dp,
        modifier = modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(
                    Icons.Rounded.Headphones,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSecondaryContainer,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(Modifier.width(8.dp))
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .clickable { expanded = !expanded },
                    verticalArrangement = Arrangement.Center
                ) {
                    Text(
                        text = playbackState.chapterTitle.ifBlank { "Глава ${playbackState.chapterIndex + 1}" },
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    val metaText = buildString {
                        append(formatDurationMs(playbackState.positionMs))
                        append(" / ")
                        append(formatDurationMs(playbackState.durationMs))
                        append(" · ${formatSpeedLabel(playbackState.speed)}")
                        if (playbackState.stopAtChapterEnd) {
                            append(" · стоп в конце")
                        } else if (playbackState.sleepRemainingSeconds != null) {
                            val sec = playbackState.sleepRemainingSeconds
                            append(" · сон ${sec / 60}:${(sec % 60).toString().padStart(2, '0')}")
                        }
                    }
                    Text(
                        text = playbackState.errorMessage ?: metaText,
                        style = MaterialTheme.typography.labelSmall,
                        color = if (playbackState.errorMessage != null) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.8f)
                        },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                IconButton(
                    onClick = { expanded = !expanded },
                    modifier = Modifier.testTag("audiobook_player_settings_toggle")
                ) {
                    Icon(
                        Icons.Rounded.Timer,
                        contentDescription = "Скорость и таймер сна",
                        tint = MaterialTheme.colorScheme.onSecondaryContainer
                    )
                }
                IconButton(
                    onClick = { AudiobookPlaybackService.stop(context) },
                    modifier = Modifier.testTag("audiobook_player_stop_button")
                ) {
                    Icon(
                        Icons.Rounded.Close,
                        contentDescription = "Остановить фоновый плеер",
                        tint = MaterialTheme.colorScheme.onSecondaryContainer
                    )
                }
            }

            if (playbackState.durationMs > 0L) {
                Slider(
                    value = playbackState.positionMs.toFloat().coerceIn(0f, playbackState.durationMs.toFloat()),
                    onValueChange = { pos -> AudiobookPlaybackService.seekTo(context, pos.toLong()) },
                    valueRange = 0f..playbackState.durationMs.toFloat().coerceAtLeast(1f),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("audiobook_seek_slider")
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(
                    onClick = { AudiobookPlaybackService.prevChapter(context) },
                    modifier = Modifier.testTag("audiobook_prev_chapter")
                ) {
                    Icon(Icons.Rounded.SkipPrevious, contentDescription = "Предыдущая глава")
                }
                IconButton(
                    onClick = { AudiobookPlaybackService.skipBy(context, -15_000L) },
                    modifier = Modifier.testTag("audiobook_rewind_15s")
                ) {
                    Icon(Icons.Rounded.Replay10, contentDescription = "Назад на 15 секунд")
                }
                IconButton(
                    onClick = { AudiobookPlaybackService.togglePlayPause(context) },
                    modifier = Modifier.testTag("audiobook_toggle_play_pause")
                ) {
                    Icon(
                        imageVector = if (playbackState.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                        contentDescription = if (playbackState.isPlaying) "Пауза" else "Воспроизвести",
                        modifier = Modifier.size(30.dp),
                        tint = MaterialTheme.colorScheme.primary
                    )
                }
                IconButton(
                    onClick = { AudiobookPlaybackService.skipBy(context, 15_000L) },
                    modifier = Modifier.testTag("audiobook_forward_15s")
                ) {
                    Icon(Icons.Rounded.Forward10, contentDescription = "Вперёд на 15 секунд")
                }
                IconButton(
                    onClick = { AudiobookPlaybackService.nextChapter(context) },
                    modifier = Modifier.testTag("audiobook_next_chapter")
                ) {
                    Icon(Icons.Rounded.SkipNext, contentDescription = "Следующая глава")
                }
            }

            AnimatedVisibility(visible = expanded) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    HorizontalDivider()
                    Text("Скорость речи", style = MaterialTheme.typography.labelMedium)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        AUDIOBOOK_SPEED_PRESETS.forEach { sp ->
                            FilterChip(
                                selected = abs(playbackState.speed - sp) < 0.04f,
                                onClick = { AudiobookPlaybackService.setSpeed(context, sp) },
                                label = { Text(formatSpeedLabel(sp)) },
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("audiobook_speed_${(sp * 100).toInt()}")
                            )
                        }
                    }

                    Text("Таймер сна", style = MaterialTheme.typography.labelMedium)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        FilterChip(
                            selected = playbackState.sleepTimerMinutes == null && !playbackState.stopAtChapterEnd,
                            onClick = { AudiobookPlaybackService.setSleepTimer(context, null, false) },
                            label = { Text("Выкл") },
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("audiobook_sleep_off")
                        )
                        AUDIOBOOK_SLEEP_PRESETS_MIN.forEach { mins ->
                            FilterChip(
                                selected = playbackState.sleepTimerMinutes == mins,
                                onClick = { AudiobookPlaybackService.setSleepTimer(context, mins, false) },
                                label = { Text("$mins мин") },
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("audiobook_sleep_$mins")
                            )
                        }
                        FilterChip(
                            selected = playbackState.stopAtChapterEnd,
                            onClick = { AudiobookPlaybackService.setSleepTimer(context, null, true) },
                            label = { Text("До конца главы") },
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("audiobook_sleep_chapter_end")
                        )
                    }
                }
            }
        }
    }
}

private fun formatDurationMs(ms: Long): String {
    val totalSec = (ms.coerceAtLeast(0L) / 1000L).toInt()
    val min = totalSec / 60
    val sec = totalSec % 60
    return if (min >= 60) {
        val h = min / 60
        val m = min % 60
        String.format(Locale.ROOT, "%d:%02d:%02d", h, m, sec)
    } else {
        String.format(Locale.ROOT, "%d:%02d", min, sec)
    }
}

private fun formatSpeedLabel(speed: Float): String =
    String.format(Locale.ROOT, "%.2f×", speed).replace(".00×", ".0×")
