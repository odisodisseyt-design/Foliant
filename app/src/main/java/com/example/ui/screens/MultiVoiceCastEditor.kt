package com.example.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.CallMerge
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.RecordVoiceOver
import androidx.compose.material.icons.rounded.VolumeUp
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.data.BookVoiceCast
import com.example.data.NeuralTtsProvider
import com.example.data.VoiceRoleProfile
import com.example.data.suggestedVoicesForProvider

/**
 * Editable role-to-voice casting panel for experimental multi-voice audiobook generation.
 * Users can tweak each character's voice ID, Russian acting instruction, preview the voice,
 * or merge duplicate character names before generating chapters.
 */
@Composable
fun MultiVoiceCastEditor(
    cast: BookVoiceCast?,
    activeChapterIndex: Int,
    provider: NeuralTtsProvider,
    isAnalyzing: Boolean,
    previewingRoleId: String?,
    onAnalyzeChapter: () -> Unit,
    onUpdateRole: (roleId: String, voiceId: String, styleInstruction: String) -> Unit,
    onMergeRole: (sourceRoleId: String, targetRoleId: String) -> Unit,
    onPreviewRole: (VoiceRoleProfile) -> Unit
) {
    val availableVoices = remember(provider) { suggestedVoicesForProvider(provider) }
    val activeScript = cast?.chapterScripts?.get(activeChapterIndex)

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        // Provider honesty banner
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.45f),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = "Экспериментально · многоголосая озвучка",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSecondaryContainer
                )
                val hint = when (provider) {
                    NeuralTtsProvider.GEMINI, NeuralTtsProvider.OPENAI ->
                        "${provider.shortName} поддерживает разные голоса и манеру речи («бабушка», «дедушка», «ребёнок»). Сегментов больше, чем в обычном режиме."
                    NeuralTtsProvider.OPENROUTER, NeuralTtsProvider.CUSTOM ->
                        "${provider.shortName}: многоголосие зависит от выбранной модели. Укажите разные ID голосов вручную, если модель их поддерживает."
                }
                Text(
                    text = hint,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSecondaryContainer
                )
            }
        }

        // Analyze button
        Button(
            onClick = onAnalyzeChapter,
            enabled = !isAnalyzing,
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .testTag("analyze_voice_cast_button")
        ) {
            if (isAnalyzing) {
                CircularProgressIndicator(
                    modifier = Modifier.size(18.dp),
                    strokeWidth = 2.dp,
                    color = MaterialTheme.colorScheme.onPrimary
                )
                Spacer(Modifier.width(8.dp))
                Text("ИИ подбирает роли в гл. ${activeChapterIndex + 1}…")
            } else {
                Icon(Icons.Rounded.AutoAwesome, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(
                    if (activeScript != null) {
                        "Пересобрать роли для гл. ${activeChapterIndex + 1}"
                    } else {
                        "Подобрать голоса ИИ (гл. ${activeChapterIndex + 1})"
                    }
                )
            }
        }

        if (cast != null && cast.roles.isNotEmpty()) {
            val scriptInfo = if (activeScript != null) {
                "Ролей в книге: ${cast.roles.size} · реплик в гл. ${activeChapterIndex + 1}: ${activeScript.segments.size}"
            } else {
                "Ролей в книге: ${cast.roles.size} (при старте гл. ${activeChapterIndex + 1} ИИ разметит реплики автоматически)"
            }
            Text(
                text = scriptInfo,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            cast.roles.forEach { role ->
                RoleEditorCard(
                    role = role,
                    allRoles = cast.roles,
                    availableVoices = availableVoices.map { it.id to it.hint },
                    isPreviewing = previewingRoleId == role.id,
                    onUpdate = { v, instr -> onUpdateRole(role.id, v, instr) },
                    onMergeInto = { targetId -> onMergeRole(role.id, targetId) },
                    onPreview = { onPreviewRole(role) }
                )
            }
        }
    }
}

@Composable
private fun RoleEditorCard(
    role: VoiceRoleProfile,
    allRoles: List<VoiceRoleProfile>,
    availableVoices: List<Pair<String, String>>,
    isPreviewing: Boolean,
    onUpdate: (voiceId: String, styleInstruction: String) -> Unit,
    onMergeInto: (targetRoleId: String) -> Unit,
    onPreview: () -> Unit
) {
    var voiceMenuOpen by remember { mutableStateOf(false) }
    var mergeMenuOpen by remember { mutableStateOf(false) }
    var voiceDraft by remember(role.id, role.voiceId) { mutableStateOf(role.voiceId) }
    var styleDraft by remember(role.id, role.styleInstruction) { mutableStateOf(role.styleInstruction) }
    val otherRoles = remember(allRoles, role.id) { allRoles.filter { it.id != role.id } }

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = if (role.isNarrator) {
            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.35f)
        } else {
            MaterialTheme.colorScheme.surfaceContainerLow
        },
        modifier = Modifier
            .fillMaxWidth()
            .testTag("voice_role_card_${role.id}")
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Surface(
                    shape = CircleShape,
                    color = if (role.isNarrator) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.secondaryContainer,
                    modifier = Modifier.size(36.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            Icons.Rounded.RecordVoiceOver,
                            contentDescription = null,
                            tint = if (role.isNarrator) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSecondaryContainer,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
                Spacer(Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = role.name,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    val meta = buildString {
                        if (role.genderAgeHint.isNotBlank()) append(role.genderAgeHint)
                        if (role.lineCount > 0) {
                            if (isNotEmpty()) append(" · ")
                            append("реплик: ${role.lineCount}")
                        }
                    }.ifBlank { if (role.isNarrator) "Текст автора" else "Персонаж" }
                    Text(
                        text = meta,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                if (!role.isNarrator && otherRoles.isNotEmpty()) {
                    Box {
                        IconButton(
                            onClick = { mergeMenuOpen = true },
                            modifier = Modifier.testTag("merge_role_btn_${role.id}")
                        ) {
                            Icon(
                                Icons.Rounded.CallMerge,
                                contentDescription = "Объединить с другой ролью",
                                modifier = Modifier.size(20.dp),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        DropdownMenu(expanded = mergeMenuOpen, onDismissRequest = { mergeMenuOpen = false }) {
                            otherRoles.forEach { target ->
                                DropdownMenuItem(
                                    text = { Text("Объединить в «${target.name}»") },
                                    onClick = {
                                        mergeMenuOpen = false
                                        onMergeInto(target.id)
                                    }
                                )
                            }
                        }
                    }
                }

                IconButton(
                    onClick = onPreview,
                    enabled = !isPreviewing,
                    modifier = Modifier.testTag("preview_role_btn_${role.id}")
                ) {
                    if (isPreviewing) {
                        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                    } else {
                        Icon(
                            Icons.Rounded.VolumeUp,
                            contentDescription = "Прослушать пробу голоса",
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
            }

            // Voice selector (catalog dropdown or free-form voice ID)
            if (availableVoices.isNotEmpty()) {
                Box(modifier = Modifier.fillMaxWidth()) {
                    val currentHint = availableVoices.firstOrNull { it.first == role.voiceId }?.second
                    OutlinedButton(
                        onClick = { voiceMenuOpen = true },
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                    ) {
                        Text(
                            text = if (currentHint != null) {
                                "Голос: ${role.voiceId} ($currentHint)"
                            } else {
                                "Голос: ${role.voiceId.ifBlank { "выбрать" }}"
                            },
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        Icon(Icons.Rounded.ExpandMore, contentDescription = null)
                    }
                    DropdownMenu(expanded = voiceMenuOpen, onDismissRequest = { voiceMenuOpen = false }) {
                        availableVoices.forEach { (id, hint) ->
                            DropdownMenuItem(
                                text = { Text("$id — $hint") },
                                onClick = {
                                    voiceMenuOpen = false
                                    voiceDraft = id
                                    onUpdate(id, styleDraft)
                                }
                            )
                        }
                    }
                }
            } else {
                OutlinedTextField(
                    value = voiceDraft,
                    onValueChange = {
                        voiceDraft = it
                        onUpdate(it, styleDraft)
                    },
                    label = { Text("ID голоса (для модели)") },
                    singleLine = true,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth()
                )
            }

            // Acting instruction for age/timber/tone (Gemini & OpenAI)
            OutlinedTextField(
                value = styleDraft,
                onValueChange = {
                    styleDraft = it
                    onUpdate(voiceDraft, it)
                },
                label = { Text("Манера речи (например: бабушка, неторопливо)") },
                maxLines = 2,
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}
