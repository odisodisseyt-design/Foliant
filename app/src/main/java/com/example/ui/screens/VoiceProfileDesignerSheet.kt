package com.example.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.RecordVoiceOver
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.DEFAULT_VOICE_DESIGN_REF_TEXT
import com.example.data.QwenTtsServerClient
import com.example.data.SynthesizedAudio
import com.example.data.VOICE_DESIGN_LANGUAGES
import com.example.data.VOICE_DESIGN_TAG_GROUPS
import com.example.data.VoiceDesignRequest
import com.example.data.VoiceProfileInfo
import com.example.data.slugifyVoiceId
import com.example.ui.theme.LiterataFontFamily
import kotlinx.coroutines.launch
import java.util.Locale

/**
 * Bottom sheet for designing and saving a reusable Qwen3-TTS VoiceDesign profile
 * (name, latin ID, instruct description + quick Russian tags, language, ref_text, x-vector mode).
 * Generates a short reference WAV on the PC, lets the user preview it, and assigns it to the book.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun VoiceProfileDesignerSheet(
    qwenClient: QwenTtsServerClient,
    initialProfile: VoiceProfileInfo? = null,
    onPlaySample: (SynthesizedAudio) -> Unit,
    onSavedAndAssign: (VoiceProfileInfo) -> Unit,
    onShowMessage: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()

    var displayName by remember(initialProfile) {
        mutableStateOf(initialProfile?.displayName ?: "")
    }
    var voiceId by remember(initialProfile) {
        mutableStateOf(initialProfile?.voiceId ?: "")
    }
    var voiceIdEditedManually by remember(initialProfile) {
        mutableStateOf(initialProfile != null)
    }
    var instruct by remember(initialProfile) {
        mutableStateOf(
            initialProfile?.instruct?.ifBlank {
                "Спокойный мужской баритон 35–40 лет, тёплый бархатный тембр, чёткая дикция и естественные паузы, подача аудиокниги."
            } ?: "Спокойный мужской баритон 35–40 лет, тёплый бархатный тембр, чёткая дикция и естественные паузы, подача аудиокниги."
        )
    }
    var language by remember(initialProfile) {
        mutableStateOf(initialProfile?.language?.ifBlank { "Russian" } ?: "Russian")
    }
    var refText by remember(initialProfile) {
        mutableStateOf(initialProfile?.refText?.ifBlank { DEFAULT_VOICE_DESIGN_REF_TEXT } ?: DEFAULT_VOICE_DESIGN_REF_TEXT)
    }
    var xVectorOnly by remember(initialProfile) {
        mutableStateOf(initialProfile?.xVectorOnly ?: false)
    }

    var isGenerating by remember { mutableStateOf(false) }
    var isLoadingSample by remember { mutableStateOf(false) }
    var generatedProfile by remember(initialProfile) { mutableStateOf(initialProfile) }
    var cachedSample by remember { mutableStateOf<SynthesizedAudio?>(null) }
    var errorText by remember { mutableStateOf<String?>(null) }

    fun appendTag(tag: String) {
        val current = instruct.trim()
        if (current.contains(tag, ignoreCase = true)) return
        instruct = if (current.isEmpty()) tag.replaceFirstChar { it.uppercase() }
        else "${current.trimEnd('.', ',')}, $tag"
    }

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
                    Icons.Rounded.RecordVoiceOver,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(24.dp)
                )
                Spacer(Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = if (initialProfile != null) "Обновить профиль голоса" else "Новый голос (VoiceDesign)",
                        fontFamily = LiterataFontFamily,
                        fontSize = 20.sp,
                        fontWeight = FontWeight.Medium
                    )
                    Text(
                        text = "ПК создаст короткий эталонный WAV через VoiceDesign 1.7B",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            OutlinedTextField(
                value = displayName,
                onValueChange = { next ->
                    displayName = next
                    if (!voiceIdEditedManually) {
                        voiceId = slugifyVoiceId(next)
                    }
                    errorText = null
                },
                label = { Text("Название диктора") },
                placeholder = { Text("Например: Спокойный баритон") },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("voice_design_name_input")
            )

            OutlinedTextField(
                value = voiceId,
                onValueChange = { next ->
                    voiceIdEditedManually = true
                    voiceId = next.lowercase().replace(Regex("[^a-z0-9_-]"), "_").take(40)
                    errorText = null
                },
                label = { Text("ID профиля (латиница)") },
                placeholder = { Text("narrator_calm_ru") },
                supportingText = { Text("Сохраняется на ПК в папке voices/ и переиспользуется во всех главах") },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("voice_design_id_input")
            )

            Text("Язык синтеза", style = MaterialTheme.typography.labelMedium)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                VOICE_DESIGN_LANGUAGES.forEach { (code, label) ->
                    FilterChip(
                        selected = language.equals(code, ignoreCase = true),
                        onClick = { language = code },
                        label = { Text(label) },
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .testTag("voice_design_lang_${code.lowercase()}")
                    )
                }
            }

            HorizontalDivider()

            Text("Конструктор описания (VoiceDesign)", style = MaterialTheme.typography.labelMedium)
            VOICE_DESIGN_TAG_GROUPS.forEach { group ->
                Text(
                    text = group.title,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    group.tags.forEach { tag ->
                        FilterChip(
                            selected = instruct.contains(tag, ignoreCase = true),
                            onClick = { appendTag(tag) },
                            label = { Text(tag, style = MaterialTheme.typography.labelSmall) },
                            modifier = Modifier.heightIn(min = 48.dp)
                        )
                    }
                }
            }

            OutlinedTextField(
                value = instruct,
                onValueChange = { instruct = it; errorText = null },
                label = { Text("Описание голоса (instruct)") },
                placeholder = { Text("Опишите возраст, пол, тембр, характер и темп речи") },
                minLines = 3,
                maxLines = 5,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("voice_design_instruct_input")
            )

            OutlinedTextField(
                value = refText,
                onValueChange = { refText = it; errorText = null },
                label = { Text("Эталонная фраза (3–15 сек)") },
                supportingText = { Text("Этот текст произнесёт модель для создания образца голоса") },
                minLines = 2,
                maxLines = 4,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("voice_design_ref_text_input")
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                    Text(
                        text = if (xVectorOnly) "Только тембр (x-vector)" else "С текстом эталона (ref_text)",
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Text(
                        text = if (xVectorOnly) {
                            "Быстрее, но чуть ниже сходство с образцом"
                        } else {
                            "Рекомендуется: максимальная стабильность голоса на всю книгу"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = !xVectorOnly,
                    onCheckedChange = { useRefText -> xVectorOnly = !useRefText },
                    modifier = Modifier.testTag("voice_design_ref_mode_switch")
                )
            }

            errorText?.let { err ->
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.errorContainer,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = err,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier.padding(12.dp)
                    )
                }
            }

            Button(
                onClick = {
                    if (isGenerating) return@Button
                    val safeName = displayName.trim().ifBlank { "Диктор" }
                    val safeId = voiceId.trim().ifBlank { slugifyVoiceId(safeName) }.ifBlank { "narrator_${System.currentTimeMillis() % 10000}" }
                    if (instruct.trim().length < 5) {
                        errorText = "Опишите желаемый голос в поле instruct."
                        return@Button
                    }
                    if (refText.trim().length < 8) {
                        errorText = "Введите короткую эталонную фразу (минимум несколько слов)."
                        return@Button
                    }
                    voiceId = safeId
                    displayName = safeName
                    scope.launch {
                        isGenerating = true
                        errorText = null
                        cachedSample = null
                        val res = qwenClient.designVoiceProfile(
                            VoiceDesignRequest(
                                voiceId = safeId,
                                displayName = safeName,
                                instruct = instruct.trim(),
                                language = language,
                                refText = refText.trim(),
                                xVectorOnly = xVectorOnly,
                                overwrite = true
                            )
                        )
                        isGenerating = false
                        res.onSuccess { created ->
                            generatedProfile = created
                            onShowMessage("Проба голоса «${created.displayName}» создана!")
                        }.onFailure { err ->
                            errorText = err.localizedMessage ?: "Не удалось создать голос на ПК."
                        }
                    }
                },
                enabled = !isGenerating,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .testTag("voice_design_generate_button")
            ) {
                if (isGenerating) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.onPrimary
                    )
                    Spacer(Modifier.width(8.dp))
                    Text("Генерация пробы на ПК…")
                } else {
                    Icon(Icons.Rounded.AutoAwesome, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(if (generatedProfile != null) "Перегенерировать пробу" else "Сгенерировать пробу")
                }
            }

            val readyProfile = generatedProfile
            if (readyProfile != null) {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.55f),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        val durLabel = if (readyProfile.durationSec > 0.1) {
                            String.format(Locale.ROOT, " · %.1f сек", readyProfile.durationSec)
                        } else ""
                        Text(
                            text = "Готов профиль «${readyProfile.displayName}» (${readyProfile.voiceId})$durLabel",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSecondaryContainer
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedButton(
                                onClick = {
                                    val cached = cachedSample
                                    if (cached != null) {
                                        onPlaySample(cached)
                                        return@OutlinedButton
                                    }
                                    if (isLoadingSample) return@OutlinedButton
                                    scope.launch {
                                        isLoadingSample = true
                                        val res = qwenClient.fetchVoiceSampleAudio(readyProfile.voiceId)
                                        isLoadingSample = false
                                        res.onSuccess { audio ->
                                            cachedSample = audio
                                            onPlaySample(audio)
                                        }.onFailure { err ->
                                            onShowMessage(err.localizedMessage ?: "Не удалось загрузить пробу.")
                                        }
                                    }
                                },
                                enabled = !isLoadingSample,
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp)
                                    .testTag("voice_design_preview_button")
                            ) {
                                if (isLoadingSample) {
                                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                                } else {
                                    Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                                }
                                Spacer(Modifier.width(4.dp))
                                Text("Прослушать")
                            }
                            Button(
                                onClick = {
                                    onSavedAndAssign(readyProfile)
                                    onDismiss()
                                },
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp)
                                    .testTag("voice_design_assign_button")
                            ) {
                                Icon(Icons.Rounded.Check, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Назначить")
                            }
                        }
                    }
                }
            }
        }
    }
}
