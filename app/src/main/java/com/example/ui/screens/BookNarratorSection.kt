package com.example.ui.screens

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
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.RecordVoiceOver
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.data.BookNarratorProfile
import com.example.data.NeuralTtsProvider
import com.example.data.QWEN_MODEL_BASE_0_6B
import com.example.data.QWEN_MODEL_BASE_1_7B
import com.example.data.QwenTtsServerClient
import com.example.data.SynthesizedAudio
import com.example.data.VoiceProfileInfo
import kotlinx.coroutines.launch
import java.util.Locale

/**
 * Per-book narrator profile selector and manager shown in SINGLE_VOICE mode.
 * Lets the user pin a specific voice profile to the book, pick Base 1.7B vs 0.6B,
 * preview saved voices, delete profiles, or launch the VoiceDesign creator sheet.
 */
@Composable
fun BookNarratorSection(
    provider: NeuralTtsProvider,
    narratorProfile: BookNarratorProfile?,
    globalDefaultVoice: String,
    qwenClient: QwenTtsServerClient,
    customBaseUrl: String,
    onSaveProfile: (BookNarratorProfile) -> Unit,
    onOpenDesigner: (VoiceProfileInfo?) -> Unit,
    onPlaySample: (SynthesizedAudio) -> Unit,
    onShowMessage: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val scope = rememberCoroutineScope()
    val isCustomServer = provider == NeuralTtsProvider.CUSTOM

    var remoteVoices by remember { mutableStateOf<List<VoiceProfileInfo>>(emptyList()) }
    var isLoadingVoices by remember { mutableStateOf(false) }
    var previewingVoiceId by remember { mutableStateOf<String?>(null) }
    var deleteCandidate by remember { mutableStateOf<VoiceProfileInfo?>(null) }

    var manualVoiceDraft by remember(narratorProfile?.voiceId, globalDefaultVoice) {
        mutableStateOf(narratorProfile?.voiceId?.ifBlank { globalDefaultVoice } ?: globalDefaultVoice)
    }
    val preferredModel = narratorProfile?.preferredBaseModel?.ifBlank { QWEN_MODEL_BASE_1_7B }
        ?: QWEN_MODEL_BASE_1_7B

    fun refreshVoices() {
        if (!isCustomServer || customBaseUrl.isBlank() || isLoadingVoices) return
        scope.launch {
            isLoadingVoices = true
            val res = qwenClient.fetchAvailableVoices(customBaseUrl)
            isLoadingVoices = false
            res.onSuccess { list ->
                remoteVoices = list
            }.onFailure { err ->
                onShowMessage(err.localizedMessage ?: "Не удалось загрузить голоса с ПК.")
            }
        }
    }

    LaunchedEffect(isCustomServer, customBaseUrl) {
        if (isCustomServer && customBaseUrl.isNotBlank()) {
            refreshVoices()
        }
    }

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    Icons.Rounded.RecordVoiceOver,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp)
                )
                Spacer(Modifier.width(8.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Диктор книги",
                        style = MaterialTheme.typography.titleSmall
                    )
                    val pinnedLabel = narratorProfile?.displayName?.ifBlank { narratorProfile.voiceId }
                        ?.takeIf { it.isNotBlank() }
                        ?: globalDefaultVoice.ifBlank { "по умолчанию" }
                    Text(
                        text = "Закреплён: $pinnedLabel",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.secondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                if (isCustomServer) {
                    IconButton(
                        onClick = { refreshVoices() },
                        enabled = !isLoadingVoices,
                        modifier = Modifier.testTag("refresh_server_voices_button")
                    ) {
                        if (isLoadingVoices) {
                            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                        } else {
                            Icon(Icons.Rounded.Refresh, contentDescription = "Обновить список голосов")
                        }
                    }
                }
            }

            if (isCustomServer) {
                // Saved VoiceDesign / server voice profiles picker
                if (remoteVoices.isNotEmpty()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        remoteVoices.forEach { vp ->
                            val selected = narratorProfile?.voiceId == vp.voiceId ||
                                (narratorProfile == null && manualVoiceDraft == vp.voiceId)
                            FilterChip(
                                selected = selected,
                                onClick = {
                                    manualVoiceDraft = vp.voiceId
                                    onSaveProfile(
                                        BookNarratorProfile(
                                            voiceId = vp.voiceId,
                                            displayName = vp.displayName,
                                            styleInstruction = vp.instruct,
                                            preferredBaseModel = preferredModel
                                        )
                                    )
                                    onShowMessage("Диктор «${vp.displayName}» закреплён за книгой.")
                                },
                                label = { Text(vp.displayName, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                leadingIcon = if (selected) {
                                    {
                                        Icon(
                                            Icons.Rounded.CheckCircle,
                                            contentDescription = "Выбран",
                                            modifier = Modifier.size(16.dp)
                                        )
                                    }
                                } else null,
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("narrator_profile_chip_${vp.voiceId}")
                            )
                        }
                    }

                    val activeRemote = remoteVoices.firstOrNull { it.voiceId == narratorProfile?.voiceId }
                    if (activeRemote != null) {
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = MaterialTheme.colorScheme.surfaceContainer,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 10.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    val dur = if (activeRemote.durationSec > 0.1) {
                                        String.format(Locale.ROOT, " · %.1f с", activeRemote.durationSec)
                                    } else ""
                                    Text(
                                        text = "${activeRemote.voiceId} · ${activeRemote.language}$dur",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    if (activeRemote.instruct.isNotBlank()) {
                                        Text(
                                            text = activeRemote.instruct,
                                            style = MaterialTheme.typography.bodySmall,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                                IconButton(
                                    onClick = {
                                        if (previewingVoiceId != null) return@IconButton
                                        scope.launch {
                                            previewingVoiceId = activeRemote.voiceId
                                            val res = qwenClient.fetchVoiceSampleAudio(activeRemote.voiceId, customBaseUrl)
                                            previewingVoiceId = null
                                            res.onSuccess(onPlaySample)
                                                .onFailure { err ->
                                                    onShowMessage(err.localizedMessage ?: "Не удалось загрузить пробу.")
                                                }
                                        }
                                    },
                                    modifier = Modifier.testTag("preview_selected_narrator")
                                ) {
                                    if (previewingVoiceId == activeRemote.voiceId) {
                                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                                    } else {
                                        Icon(Icons.Rounded.PlayArrow, contentDescription = "Прослушать пробу диктора")
                                    }
                                }
                                IconButton(
                                    onClick = { onOpenDesigner(activeRemote) },
                                    modifier = Modifier.testTag("edit_selected_narrator")
                                ) {
                                    Icon(Icons.Rounded.Edit, contentDescription = "Изменить или перегенерировать профиль")
                                }
                                IconButton(
                                    onClick = { deleteCandidate = activeRemote },
                                    modifier = Modifier.testTag("delete_selected_narrator")
                                ) {
                                    Icon(
                                        Icons.Rounded.DeleteOutline,
                                        contentDescription = "Удалить профиль голоса",
                                        tint = MaterialTheme.colorScheme.error
                                    )
                                }
                            }
                        }
                    }
                } else {
                    Text(
                        text = if (isLoadingVoices) {
                            "Загружаем профили с ПК…"
                        } else {
                            "Создайте первый голос через VoiceDesign или впишите ID голоса вручную."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                // Model choice for Qwen3-TTS cloning (Base 1.7B vs Base 0.6B)
                Text("Модель озвучки глав (для этой книги)", style = MaterialTheme.typography.labelSmall)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    listOf(
                        QWEN_MODEL_BASE_1_7B to "Base 1.7B (качество)",
                        QWEN_MODEL_BASE_0_6B to "Base 0.6B (быстрее)"
                    ).forEach { (modelId, label) ->
                        FilterChip(
                            selected = preferredModel == modelId,
                            onClick = {
                                onSaveProfile(
                                    BookNarratorProfile(
                                        voiceId = narratorProfile?.voiceId ?: manualVoiceDraft.trim(),
                                        displayName = narratorProfile?.displayName ?: manualVoiceDraft.trim(),
                                        styleInstruction = narratorProfile?.styleInstruction.orEmpty(),
                                        preferredBaseModel = modelId
                                    )
                                )
                            },
                            label = { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .testTag("book_qwen_model_$modelId")
                        )
                    }
                }

                OutlinedButton(
                    onClick = { onOpenDesigner(null) },
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag("open_voice_designer_button")
                ) {
                    Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Создать голос (VoiceDesign)")
                }
            }

            // Manual Voice ID override for any provider
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedTextField(
                    value = manualVoiceDraft,
                    onValueChange = { manualVoiceDraft = it },
                    label = { Text("ID голоса книги") },
                    placeholder = { Text(globalDefaultVoice.ifBlank { "narrator_calm_ru" }) },
                    singleLine = true,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("book_narrator_id_input")
                )
                TextButton(
                    onClick = {
                        val trimmed = manualVoiceDraft.trim()
                        onSaveProfile(
                            BookNarratorProfile(
                                voiceId = trimmed,
                                displayName = trimmed.ifBlank { "По умолчанию" },
                                styleInstruction = narratorProfile?.styleInstruction.orEmpty(),
                                preferredBaseModel = preferredModel
                            )
                        )
                        onShowMessage("Диктор книги сохранён.")
                    },
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("save_book_narrator_button")
                ) {
                    Text("Задать")
                }
            }
        }
    }

    val toDelete = deleteCandidate
    if (toDelete != null) {
        AlertDialog(
            onDismissRequest = { deleteCandidate = null },
            title = { Text("Удалить профиль «${toDelete.displayName}»?") },
            text = { Text("Эталонный WAV и метаданные будут удалены с ПК. Уже озвученные главы на телефоне останутся.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        deleteCandidate = null
                        scope.launch {
                            val res = qwenClient.deleteVoiceProfile(toDelete.voiceId, customBaseUrl)
                            res.onSuccess {
                                remoteVoices = remoteVoices.filterNot { it.voiceId == toDelete.voiceId }
                                if (narratorProfile?.voiceId == toDelete.voiceId) {
                                    onSaveProfile(BookNarratorProfile(preferredBaseModel = preferredModel))
                                }
                                onShowMessage("Профиль «${toDelete.displayName}» удалён.")
                            }.onFailure { err ->
                                onShowMessage(err.localizedMessage ?: "Не удалось удалить профиль.")
                            }
                        }
                    }
                ) {
                    Text("Удалить", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { deleteCandidate = null }) {
                    Text("Отмена")
                }
            }
        )
    }
}
