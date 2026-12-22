package com.example.ui.screens

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.RecordVoiceOver
import androidx.compose.material.icons.rounded.SmartToy
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.example.data.AiCompanionService
import com.example.data.GeminiSettingsStore
import com.example.data.NeuralTtsProvider
import com.example.data.QwenTtsServerClient
import com.example.data.isPrivateOrTailscaleEndpoint
import com.example.data.normalizeOpenAiBaseUrl
import kotlinx.coroutines.launch

@Composable
fun NeuralTtsSettingsCard(
    geminiSettingsStore: GeminiSettingsStore,
    companionService: AiCompanionService?,
    onShowMessage: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val ttsSettings by geminiSettingsStore.ttsSettings.collectAsState()
    val aiConfig by geminiSettingsStore.config.collectAsState()
    val scope = rememberCoroutineScope()

    val activeProvider = ttsSettings.neuralTtsProvider
    val configuredProviders = remember(ttsSettings, aiConfig) {
        geminiSettingsStore.getConfiguredNeuralTtsProviders()
    }
    val hasMatchingTextKey = remember(activeProvider, aiConfig) {
        val matching = activeProvider.matchingTextProvider
        matching != null && matching in aiConfig.configuredProviders
    }
    val isActiveReady = activeProvider in configuredProviders

    var baseUrlDraft by remember { mutableStateOf(ttsSettings.neuralTtsCustomBaseUrl) }
    var modelDraft by remember { mutableStateOf(ttsSettings.neuralTtsModel) }
    var voiceDraft by remember { mutableStateOf(ttsSettings.neuralTtsVoice) }
    var apiKeyDraft by remember { mutableStateOf(ttsSettings.neuralTtsApiKey) }
    var showKey by remember { mutableStateOf(false) }
    var baseUrlError by remember { mutableStateOf<String?>(null) }
    var isTesting by remember { mutableStateOf(false) }
    var testSuccess by remember { mutableStateOf<Boolean?>(null) }
    var testMessage by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(activeProvider) {
        showKey = false
        baseUrlError = null
        testSuccess = null
        testMessage = null
    }
    LaunchedEffect(
        activeProvider,
        ttsSettings.neuralTtsCustomBaseUrl,
        ttsSettings.neuralTtsModel,
        ttsSettings.neuralTtsVoice,
        ttsSettings.neuralTtsApiKey
    ) {
        baseUrlDraft = ttsSettings.neuralTtsCustomBaseUrl
        modelDraft = ttsSettings.neuralTtsModel
        voiceDraft = ttsSettings.neuralTtsVoice
        apiKeyDraft = ttsSettings.neuralTtsApiKey
    }

    Surface(
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(18.dp)) {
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
                Text(
                    text = "Нейро-диктор (озвучка)",
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.weight(1f)
                )
                if (isActiveReady) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            Icons.Rounded.CheckCircle,
                            contentDescription = "Озвучка ${activeProvider.shortName} готова",
                            tint = MaterialTheme.colorScheme.secondary,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(
                            text = activeProvider.shortName,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.secondary
                        )
                    }
                } else {
                    Text(
                        text = "Не задан",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            Spacer(Modifier.height(6.dp))
            Text(
                text = "Отдельные настройки для озвучки книг: можно выбрать Gemini, OpenRouter (например, fish-audio/s3-pro:free), OpenAI или любой свой сервер /v1/audio/speech.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Spacer(Modifier.height(12.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                NeuralTtsProvider.entries.forEach { provider ->
                    val selected = activeProvider == provider
                    val ready = provider in configuredProviders
                    FilterChip(
                        selected = selected,
                        onClick = { geminiSettingsStore.selectNeuralTtsProvider(provider) },
                        label = { Text(provider.shortName) },
                        leadingIcon = if (ready) {
                            {
                                Icon(
                                    imageVector = Icons.Rounded.CheckCircle,
                                    contentDescription = "Настроен",
                                    tint = if (selected) {
                                        MaterialTheme.colorScheme.onSecondaryContainer
                                    } else {
                                        MaterialTheme.colorScheme.secondary
                                    },
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                        } else null,
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("tts_provider_chip_${provider.name.lowercase()}")
                    )
                }
            }

            Spacer(Modifier.height(10.dp))

            if (activeProvider == NeuralTtsProvider.CUSTOM) {
                OutlinedTextField(
                    value = baseUrlDraft,
                    onValueChange = {
                        baseUrlDraft = it
                        baseUrlError = null
                        testMessage = null
                    },
                    label = { Text("Base URL (Tailscale / LAN / OpenAI)") },
                    placeholder = { Text("https://имя-пк.tailnet.ts.net/v1") },
                    supportingText = {
                        val err = baseUrlError
                        if (err != null) {
                            Text(err, color = MaterialTheme.colorScheme.error)
                        } else {
                            Text("HTTPS для внешних сайтов и Tailscale Serve; HTTP — для LAN и Tailscale 100.x")
                        }
                    },
                    isError = baseUrlError != null,
                    leadingIcon = {
                        Icon(
                            Icons.Rounded.Link,
                            contentDescription = null,
                            modifier = Modifier.size(20.dp)
                        )
                    },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("tts_custom_base_url_input")
                )
                Spacer(Modifier.height(6.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    FilterChip(
                        selected = false,
                        onClick = {
                            baseUrlDraft = "https://pc.tailnet.ts.net/v1"
                            if (modelDraft.isBlank()) modelDraft = "base_1.7b"
                        },
                        label = { Text("Tailscale HTTPS (.ts.net)") },
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("tts_preset_tailscale_https")
                    )
                    FilterChip(
                        selected = false,
                        onClick = {
                            baseUrlDraft = "http://100.64.0.1:8880/v1"
                            if (modelDraft.isBlank()) modelDraft = "base_1.7b"
                        },
                        label = { Text("Tailscale IP (100.x:8880)") },
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("tts_preset_tailscale_ip")
                    )
                }
                Spacer(Modifier.height(10.dp))
            }

            OutlinedTextField(
                value = modelDraft,
                onValueChange = {
                    modelDraft = it
                    testMessage = null
                },
                label = { Text("Модель озвучки · ${activeProvider.shortName}") },
                placeholder = {
                    Text(activeProvider.defaultModel.ifBlank { "например, fish-audio/s3-pro:free" })
                },
                leadingIcon = {
                    Icon(
                        Icons.Rounded.SmartToy,
                        contentDescription = null,
                        modifier = Modifier.size(20.dp)
                    )
                },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("tts_model_input")
            )

            if (activeProvider == NeuralTtsProvider.OPENROUTER &&
                modelDraft.trim() != "fish-audio/s3-pro:free"
            ) {
                Spacer(Modifier.height(6.dp))
                FilterChip(
                    selected = false,
                    onClick = { modelDraft = "fish-audio/s3-pro:free" },
                    label = { Text("fish-audio/s3-pro:free") },
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("tts_preset_fish_audio")
                )
            }

            if (activeProvider != NeuralTtsProvider.GEMINI) {
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(
                    value = voiceDraft,
                    onValueChange = {
                        voiceDraft = it
                        testMessage = null
                    },
                    label = { Text("ID голоса (опционально)") },
                    placeholder = {
                        Text(activeProvider.defaultVoice.ifBlank { "Оставьте пустым для голоса по умолчанию" })
                    },
                    leadingIcon = {
                        Icon(
                            Icons.Rounded.Mic,
                            contentDescription = null,
                            modifier = Modifier.size(20.dp)
                        )
                    },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("tts_voice_input")
                )
            }

            Spacer(Modifier.height(10.dp))
            OutlinedTextField(
                value = apiKeyDraft,
                onValueChange = {
                    apiKeyDraft = it
                    testMessage = null
                },
                label = { Text("Отдельный API ключ (${activeProvider.shortName})") },
                placeholder = { Text(activeProvider.keyPlaceholder) },
                supportingText = {
                    Text(
                        if (hasMatchingTextKey && apiKeyDraft.isBlank()) {
                            "Пусто — используется ключ ${activeProvider.shortName} из настроек ИИ выше (${activeProvider.keyHintUrl})"
                        } else {
                            "Где взять: ${activeProvider.keyHintUrl}"
                        }
                    )
                },
                leadingIcon = {
                    Icon(
                        Icons.Rounded.Key,
                        contentDescription = null,
                        modifier = Modifier.size(20.dp)
                    )
                },
                trailingIcon = {
                    IconButton(
                        onClick = { showKey = !showKey },
                        modifier = Modifier.testTag("toggle_tts_key_visibility")
                    ) {
                        Icon(
                            imageVector = if (showKey) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                            contentDescription = if (showKey) "Скрыть ключ озвучки" else "Показать ключ озвучки"
                        )
                    }
                },
                singleLine = true,
                visualTransformation = if (showKey) VisualTransformation.None else PasswordVisualTransformation(),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("tts_api_key_input")
            )

            Spacer(Modifier.height(12.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Button(
                    onClick = {
                        val trimmedModel = modelDraft.trim().ifBlank { activeProvider.defaultModel }
                        val trimmedKey = apiKeyDraft.trim()
                        if (activeProvider == NeuralTtsProvider.CUSTOM) {
                            val urlRes = normalizeOpenAiBaseUrl(baseUrlDraft)
                            val normalizedUrl = urlRes.getOrNull()
                            if (normalizedUrl == null) {
                                baseUrlError = urlRes.exceptionOrNull()?.message
                                    ?: "Укажите корректный Base URL."
                                return@Button
                            }
                            if (trimmedModel.isBlank()) {
                                onShowMessage("Укажите название модели озвучки.")
                                return@Button
                            }
                            if (trimmedKey.isBlank() && !isPrivateOrTailscaleEndpoint(normalizedUrl)) {
                                onShowMessage("Укажите API ключ для внешнего сервера озвучки.")
                                return@Button
                            }
                            baseUrlError = null
                            geminiSettingsStore.saveNeuralTtsCustomBaseUrl(normalizedUrl)
                        } else if (trimmedModel.isBlank()) {
                            onShowMessage("Укажите название модели озвучки.")
                            return@Button
                        }

                        geminiSettingsStore.saveNeuralTtsModel(trimmedModel, activeProvider)
                        if (activeProvider != NeuralTtsProvider.GEMINI) {
                            geminiSettingsStore.saveNeuralTtsVoice(voiceDraft, activeProvider)
                        }
                        if (trimmedKey.isNotEmpty()) {
                            geminiSettingsStore.saveNeuralTtsApiKey(trimmedKey, activeProvider)
                        } else {
                            geminiSettingsStore.clearNeuralTtsApiKey(activeProvider)
                        }
                        showKey = false
                        onShowMessage("Настройки озвучки ${activeProvider.shortName} сохранены.")
                    },
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag("save_tts_settings_button")
                ) {
                    Text("Сохранить")
                }
                OutlinedButton(
                    onClick = {
                        geminiSettingsStore.clearNeuralTtsApiKey(activeProvider)
                        apiKeyDraft = ""
                        showKey = false
                        testMessage = null
                        onShowMessage("Отдельный ключ озвучки ${activeProvider.shortName} удалён.")
                    },
                    enabled = ttsSettings.neuralTtsApiKey.isNotBlank() || apiKeyDraft.isNotBlank(),
                    colors = ButtonDefaults.outlinedButtonColors(
                        contentColor = MaterialTheme.colorScheme.error
                    ),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("delete_tts_key_button")
                ) {
                    Icon(
                        Icons.Rounded.DeleteOutline,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(Modifier.width(6.dp))
                    Text("Ключ")
                }
            }

            if (companionService != null) {
                Spacer(Modifier.height(10.dp))
                OutlinedButton(
                    onClick = {
                        if (isTesting) return@OutlinedButton
                        val customUrl = if (activeProvider == NeuralTtsProvider.CUSTOM) {
                            val urlRes = normalizeOpenAiBaseUrl(baseUrlDraft)
                            val u = urlRes.getOrNull()
                            if (u == null) {
                                baseUrlError = urlRes.exceptionOrNull()?.message
                                    ?: "Укажите корректный Base URL."
                                return@OutlinedButton
                            }
                            u
                        } else {
                            ""
                        }
                        val testModel = modelDraft.trim().ifBlank { activeProvider.defaultModel }
                        val testVoice = if (activeProvider == NeuralTtsProvider.GEMINI) {
                            ttsSettings.geminiVoiceName
                        } else {
                            voiceDraft.trim()
                        }
                        scope.launch {
                            isTesting = true
                            testSuccess = null
                            testMessage = null
                            val res = companionService.testNeuralTts(
                                provider = activeProvider,
                                model = testModel,
                                voiceName = testVoice,
                                style = ttsSettings.geminiVoiceStyle,
                                customBaseUrl = customUrl,
                                explicitApiKey = apiKeyDraft.trim()
                            )
                            isTesting = false
                            res.onSuccess { msg ->
                                testSuccess = true
                                testMessage = msg
                            }.onFailure { err ->
                                testSuccess = false
                                testMessage = err.message ?: "Не удалось проверить озвучку."
                            }
                        }
                    },
                    enabled = !isTesting,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag("test_tts_button")
                ) {
                    if (isTesting) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp
                        )
                        Spacer(Modifier.width(8.dp))
                        Text("Проверка озвучки...")
                    } else {
                        Icon(
                            Icons.Rounded.PlayArrow,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.width(6.dp))
                        Text("Проверить озвучку (${activeProvider.shortName})")
                    }
                }
                val msg = testMessage
                if (!msg.isNullOrBlank()) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = msg,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (testSuccess == true) {
                            MaterialTheme.colorScheme.secondary
                        } else {
                            MaterialTheme.colorScheme.error
                        }
                    )
                }
            }

            if (activeProvider == NeuralTtsProvider.CUSTOM) {
                val qwenClient = remember(geminiSettingsStore) { QwenTtsServerClient(geminiSettingsStore) }
                Spacer(Modifier.height(12.dp))
                PcServerControlCard(
                    qwenClient = qwenClient,
                    customBaseUrl = baseUrlDraft.trim().ifBlank { ttsSettings.neuralTtsCustomBaseUrl },
                    explicitApiKey = apiKeyDraft.trim(),
                    preferredModelId = modelDraft.trim().ifBlank { "base_1.7b" },
                    onModelSelected = { chosen ->
                        if (chosen.startsWith("base_")) {
                            modelDraft = chosen
                        }
                    },
                    onShowMessage = onShowMessage
                )
            }
        }
    }
}
