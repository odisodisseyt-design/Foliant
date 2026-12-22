package com.example.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Logout
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Backup
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.CleaningServices
import androidx.compose.material.icons.rounded.CloudDone
import androidx.compose.material.icons.rounded.CloudQueue
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.Translate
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
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.AiAssistantRepository
import com.example.data.AiCompanionService
import com.example.data.AiProvider
import com.example.data.BookCompanionStore
import com.example.data.GeminiSettingsStore
import com.example.data.ReaderFont
import com.example.data.ReaderTheme
import com.example.data.isPrivateOrTailscaleEndpoint
import com.example.data.normalizeOpenAiBaseUrl
import com.example.ui.CloudAccountState
import com.example.ui.theme.LiterataFontFamily
import com.example.ui.theme.NightBg
import com.example.engine.AudiobookLibraryStore
import com.example.engine.GitHubUpdateManager
import com.example.ui.theme.OledBg
import com.example.ui.theme.PaperBg
import com.example.ui.theme.SepiaBg
import com.example.ui.theme.toFontFamily
import com.example.ui.viewmodel.MainViewModel
import kotlinx.coroutines.launch

private val TRANSLATION_LANGS = listOf("Русский", "English", "Deutsch", "Français", "Español")

@Composable
fun ProfileScreen(
    viewModel: MainViewModel,
    geminiSettingsStore: GeminiSettingsStore,
    modifier: Modifier = Modifier,
    companionStore: BookCompanionStore? = null,
    aiRepository: AiAssistantRepository? = null,
    companionService: AiCompanionService? = null,
    updateManager: GitHubUpdateManager? = null,
    audiobookStore: AudiobookLibraryStore? = null,
    cloudAccount: CloudAccountState = CloudAccountState(),
    onGoogleSignIn: () -> Unit = {},
    onGoogleSignOut: () -> Unit = {},
    onSyncNow: () -> Unit = {}
) {
    val settings by viewModel.settingsState.collectAsState()
    val storageBytes by viewModel.localStorageBytes.collectAsState()
    val geminiConfig by geminiSettingsStore.config.collectAsState()
    val scope = rememberCoroutineScope()
    var ttsCacheBytes by remember { mutableStateOf(companionStore?.calculateTtsCacheBytes() ?: 0L) }
    var audiobooksBytes by remember { mutableStateOf(audiobookStore?.getTotalAudioBytes() ?: 0L) }

    var apiKeyDraft by remember { mutableStateOf(geminiConfig.apiKey) }
    var baseUrlDraft by remember { mutableStateOf(geminiConfig.customBaseUrl) }
    var showApiKey by remember { mutableStateOf(false) }
    var modelsExpanded by remember {
        mutableStateOf(geminiConfig.provider == AiProvider.CUSTOM && geminiConfig.primaryModel.isBlank())
    }
    var primaryModelDraft by remember { mutableStateOf(geminiConfig.primaryModel) }
    var fallbackModelDraft by remember { mutableStateOf(geminiConfig.fallbackModel) }
    var baseUrlError by remember { mutableStateOf<String?>(null) }
    var isTestingConnection by remember { mutableStateOf(false) }
    var testResultSuccess by remember { mutableStateOf<Boolean?>(null) }
    var testResultMessage by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(geminiConfig.provider) {
        showApiKey = false
        baseUrlError = null
        testResultSuccess = null
        testResultMessage = null
        if (geminiConfig.provider == AiProvider.CUSTOM && geminiConfig.primaryModel.isBlank()) {
            modelsExpanded = true
        }
    }
    LaunchedEffect(
        geminiConfig.provider,
        geminiConfig.apiKey,
        geminiConfig.customBaseUrl,
        geminiConfig.primaryModel,
        geminiConfig.fallbackModel
    ) {
        apiKeyDraft = geminiConfig.apiKey
        baseUrlDraft = geminiConfig.customBaseUrl
        primaryModelDraft = geminiConfig.primaryModel
        fallbackModelDraft = geminiConfig.fallbackModel
    }

    Box(modifier = modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .widthIn(max = 720.dp)
                .align(Alignment.TopCenter)
                .padding(horizontal = 20.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Text(
                text = "Профиль",
                fontFamily = LiterataFontFamily,
                fontSize = 30.sp,
                fontWeight = FontWeight.Medium
            )

            // Voluntary Google account & cloud perks card
            Surface(
                shape = RoundedCornerShape(22.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(18.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Surface(
                            shape = CircleShape,
                            color = if (cloudAccount.isSignedIn) {
                                MaterialTheme.colorScheme.secondaryContainer
                            } else {
                                MaterialTheme.colorScheme.primaryContainer
                            },
                            modifier = Modifier.size(56.dp)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = if (cloudAccount.isSignedIn) {
                                        Icons.Rounded.CloudDone
                                    } else {
                                        Icons.Rounded.PhoneAndroid
                                    },
                                    contentDescription = null,
                                    tint = if (cloudAccount.isSignedIn) {
                                        MaterialTheme.colorScheme.secondary
                                    } else {
                                        MaterialTheme.colorScheme.primary
                                    },
                                    modifier = Modifier.size(28.dp)
                                )
                            }
                        }
                        Spacer(Modifier.width(14.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = if (cloudAccount.isSignedIn) {
                                    cloudAccount.displayName?.takeIf { it.isNotBlank() } ?: "Аккаунт Google"
                                } else {
                                    "Локальный режим"
                                },
                                style = MaterialTheme.typography.titleMedium
                            )
                            Text(
                                text = if (cloudAccount.isSignedIn) {
                                    cloudAccount.email ?: "Облачная синхронизация активна"
                                } else {
                                    "Приложение работает полностью без входа"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            if (cloudAccount.isSignedIn) {
                                Spacer(Modifier.height(4.dp))
                                Text(
                                    text = "Прогресс, цитаты, словарь и настройки в облаке",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.secondary
                                )
                            }
                        }
                    }

                    Spacer(Modifier.height(14.dp))

                    if (cloudAccount.isSignedIn) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Button(
                                onClick = onSyncNow,
                                enabled = !cloudAccount.isSyncing,
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("sync_now_button")
                            ) {
                                if (cloudAccount.isSyncing) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(18.dp),
                                        strokeWidth = 2.dp,
                                        color = MaterialTheme.colorScheme.onPrimary
                                    )
                                } else {
                                    Icon(Icons.Rounded.Sync, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text("Синхронизировать")
                                }
                            }
                            OutlinedButton(
                                onClick = onGoogleSignOut,
                                enabled = !cloudAccount.isSyncing,
                                modifier = Modifier.testTag("google_sign_out_button")
                            ) {
                                Icon(
                                    Icons.AutoMirrored.Rounded.Logout,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(Modifier.width(6.dp))
                                Text("Выйти")
                            }
                        }
                    } else if (cloudAccount.firebaseAvailable) {
                        Text(
                            text = "Бонусы добровольного входа через Google:",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Spacer(Modifier.height(8.dp))
                        PerkRow(
                            icon = Icons.Rounded.CloudQueue,
                            text = "Облачная синхронизация прогресса, цитат и словаря"
                        )
                        Spacer(Modifier.height(6.dp))
                        PerkRow(
                            icon = Icons.Rounded.Backup,
                            text = "Резервная копия полки и настроек между устройствами"
                        )
                        Spacer(Modifier.height(6.dp))
                        PerkRow(
                            icon = Icons.Rounded.AutoAwesome,
                            text = "Встроенный ИИ Gemini (перевод, глоссарий, герои) без ключа"
                        )
                        Spacer(Modifier.height(14.dp))
                        Button(
                            onClick = onGoogleSignIn,
                            enabled = !cloudAccount.isSigningIn,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("google_sign_in_button")
                        ) {
                            if (cloudAccount.isSigningIn) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(20.dp),
                                    strokeWidth = 2.dp,
                                    color = MaterialTheme.colorScheme.onPrimary
                                )
                                Spacer(Modifier.width(8.dp))
                                Text("Подключение...")
                            } else {
                                Text("Войти через Google (по желанию)")
                            }
                        }
                    } else {
                        Text(
                            text = "В этой сборке облачные функции Google отключены — книги, прогресс, цитаты и словарь хранятся только на устройстве.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    if (!cloudAccount.errorMessage.isNullOrBlank()) {
                        Spacer(Modifier.height(8.dp))
                        Text(
                            text = cloudAccount.errorMessage,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                }
            }

            // In-app GitHub Releases updater card
            if (updateManager != null) {
                AppUpdateCard(
                    updateManager = updateManager,
                    onShowMessage = { msg -> viewModel.showToast(msg) }
                )
            }

            // Multi-provider AI API keys & models card
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                modifier = Modifier.fillMaxWidth()
            ) {
                val activeProvider = geminiConfig.provider
                Column(modifier = Modifier.padding(18.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            Icons.Rounded.AutoAwesome,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = "ИИ-помощник и ключи API",
                            style = MaterialTheme.typography.titleMedium,
                            modifier = Modifier.weight(1f)
                        )
                        when {
                            geminiConfig.isConfigured -> {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(
                                        Icons.Rounded.CheckCircle,
                                        contentDescription = "Ключ ${activeProvider.shortName} сохранён",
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
                            }
                            cloudAccount.firebaseAvailable -> {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(
                                        Icons.Rounded.CheckCircle,
                                        contentDescription = "Встроенный ИИ доступен",
                                        tint = MaterialTheme.colorScheme.secondary,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Spacer(Modifier.width(4.dp))
                                    Text(
                                        text = "Встроенный ИИ",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.secondary
                                    )
                                }
                            }
                            else -> {
                                Text(
                                    text = "Не задан",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }

                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = when {
                            activeProvider != AiProvider.GEMINI ->
                                "Ключи хранятся только на устройстве. Выбранный провайдер работает для чата, словаря, перевода и справочника. Озвучка книг настраивается отдельно ниже."
                            cloudAccount.firebaseAvailable && !geminiConfig.isConfigured ->
                                "Встроенный Gemini работает без ключа. Вы можете выбрать любой другой сервис (OpenRouter, OpenAI, NVIDIA, DeepSeek, Groq или свой сервер) для чата и перевода."
                            else ->
                                "Ключи хранятся только на этом устройстве. Можно подключить Gemini, OpenRouter, OpenAI, NVIDIA NIM, DeepSeek, Groq или любой OpenAI-совместимый сервер."
                        },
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
                        AiProvider.entries.forEach { provider ->
                            val selected = activeProvider == provider
                            val isSaved = provider in geminiConfig.configuredProviders
                            FilterChip(
                                selected = selected,
                                onClick = { geminiSettingsStore.selectProvider(provider) },
                                label = { Text(provider.shortName) },
                                leadingIcon = if (isSaved) {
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
                                    .testTag("ai_provider_chip_${provider.name.lowercase()}")
                            )
                        }
                    }

                    Spacer(Modifier.height(10.dp))

                    if (activeProvider == AiProvider.CUSTOM) {
                        OutlinedTextField(
                            value = baseUrlDraft,
                            onValueChange = {
                                baseUrlDraft = it
                                baseUrlError = null
                                testResultMessage = null
                            },
                            label = { Text("Base URL (OpenAI API)") },
                            placeholder = { Text("https://api.mistral.ai/v1") },
                            supportingText = {
                                val err = baseUrlError
                                if (err != null) {
                                    Text(err, color = MaterialTheme.colorScheme.error)
                                } else {
                                    Text("HTTPS для внешних сайтов или HTTP для локального Ollama / LM Studio")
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
                                .testTag("ai_custom_base_url_input")
                        )
                        Spacer(Modifier.height(10.dp))
                    }

                    OutlinedTextField(
                        value = apiKeyDraft,
                        onValueChange = {
                            apiKeyDraft = it
                            testResultMessage = null
                        },
                        label = { Text("API ключ · ${activeProvider.displayName}") },
                        placeholder = { Text(activeProvider.keyPlaceholder) },
                        supportingText = {
                            Text("Где взять: ${activeProvider.keyHintUrl}")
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
                                onClick = { showApiKey = !showApiKey },
                                modifier = Modifier.testTag("toggle_ai_key_visibility")
                            ) {
                                Icon(
                                    imageVector = if (showApiKey) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                                    contentDescription = if (showApiKey) "Скрыть ключ" else "Показать ключ"
                                )
                            }
                        },
                        singleLine = true,
                        visualTransformation = if (showApiKey) VisualTransformation.None else PasswordVisualTransformation(),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("ai_api_key_input")
                    )

                    Spacer(Modifier.height(12.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Button(
                            onClick = {
                                val trimmedKey = apiKeyDraft.trim()
                                if (activeProvider == AiProvider.CUSTOM) {
                                    val urlResult = normalizeOpenAiBaseUrl(baseUrlDraft)
                                    val normalizedUrl = urlResult.getOrNull()
                                    if (normalizedUrl == null) {
                                        baseUrlError = urlResult.exceptionOrNull()?.message
                                            ?: "Укажите корректный Base URL."
                                        return@Button
                                    }
                                    val modelTrimmed = primaryModelDraft.trim()
                                    if (modelTrimmed.isEmpty()) {
                                        modelsExpanded = true
                                        viewModel.showToast("Укажите название основной модели ниже.")
                                        return@Button
                                    }
                                    if (trimmedKey.isEmpty() && !isPrivateOrTailscaleEndpoint(normalizedUrl)) {
                                        viewModel.showToast("Введите API ключ для ${activeProvider.shortName}.")
                                        return@Button
                                    }
                                    baseUrlError = null
                                    geminiSettingsStore.saveBaseUrl(normalizedUrl, activeProvider)
                                    geminiSettingsStore.saveModels(modelTrimmed, fallbackModelDraft, activeProvider)
                                    if (trimmedKey.isNotEmpty()) {
                                        geminiSettingsStore.saveApiKey(trimmedKey, activeProvider)
                                    } else {
                                        geminiSettingsStore.clearApiKey(activeProvider)
                                    }
                                    showApiKey = false
                                    viewModel.showToast("Настройки ${activeProvider.shortName} сохранены.")
                                } else {
                                    if (trimmedKey.isEmpty()) {
                                        viewModel.showToast("Введите API ключ для ${activeProvider.shortName}.")
                                    } else {
                                        geminiSettingsStore.saveApiKey(trimmedKey, activeProvider)
                                        showApiKey = false
                                        viewModel.showToast("Ключ ${activeProvider.shortName} сохранён.")
                                    }
                                }
                            },
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .testTag("save_ai_key_button")
                        ) {
                            Text("Сохранить")
                        }
                        OutlinedButton(
                            onClick = {
                                geminiSettingsStore.clearApiKey(activeProvider)
                                apiKeyDraft = ""
                                showApiKey = false
                                testResultMessage = null
                                viewModel.showToast("Ключ ${activeProvider.shortName} удалён.")
                            },
                            enabled = geminiConfig.apiKey.isNotBlank() || apiKeyDraft.isNotBlank(),
                            colors = ButtonDefaults.outlinedButtonColors(
                                contentColor = MaterialTheme.colorScheme.error
                            ),
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("delete_ai_key_button")
                        ) {
                            Icon(
                                Icons.Rounded.DeleteOutline,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(Modifier.width(6.dp))
                            Text("Удалить")
                        }
                    }

                    if (aiRepository != null) {
                        Spacer(Modifier.height(10.dp))
                        OutlinedButton(
                            onClick = {
                                if (isTestingConnection) return@OutlinedButton
                                val normalizedCustomUrl = if (activeProvider == AiProvider.CUSTOM) {
                                    val urlResult = normalizeOpenAiBaseUrl(baseUrlDraft)
                                    val u = urlResult.getOrNull()
                                    if (u == null) {
                                        baseUrlError = urlResult.exceptionOrNull()?.message
                                            ?: "Укажите корректный Base URL."
                                        return@OutlinedButton
                                    }
                                    u
                                } else {
                                    activeProvider.defaultBaseUrl
                                }
                                val draftConfig = geminiConfig.copy(
                                    provider = activeProvider,
                                    apiKey = apiKeyDraft.trim(),
                                    customBaseUrl = normalizedCustomUrl,
                                    primaryModel = primaryModelDraft.trim().ifBlank { activeProvider.defaultPrimaryModel },
                                    fallbackModel = fallbackModelDraft.trim().ifBlank { activeProvider.defaultFallbackModel }
                                )
                                scope.launch {
                                    isTestingConnection = true
                                    testResultSuccess = null
                                    testResultMessage = null
                                    val res = aiRepository.testConnection(draftConfig)
                                    isTestingConnection = false
                                    res.onSuccess { msg ->
                                        testResultSuccess = true
                                        testResultMessage = msg
                                    }.onFailure { err ->
                                        testResultSuccess = false
                                        testResultMessage = err.message ?: "Не удалось подключиться."
                                    }
                                }
                            },
                            enabled = !isTestingConnection,
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .testTag("test_ai_connection_button")
                        ) {
                            if (isTestingConnection) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(18.dp),
                                    strokeWidth = 2.dp
                                )
                                Spacer(Modifier.width(8.dp))
                                Text("Проверка подключения...")
                            } else {
                                Icon(
                                    Icons.Rounded.PlayArrow,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(Modifier.width(6.dp))
                                Text("Проверить ключ (${activeProvider.shortName})")
                            }
                        }
                        val statusMsg = testResultMessage
                        if (!statusMsg.isNullOrBlank()) {
                            Spacer(Modifier.height(6.dp))
                            Text(
                                text = statusMsg,
                                style = MaterialTheme.typography.bodySmall,
                                color = if (testResultSuccess == true) {
                                    MaterialTheme.colorScheme.secondary
                                } else {
                                    MaterialTheme.colorScheme.error
                                }
                            )
                        }
                    }

                    Spacer(Modifier.height(8.dp))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .clickable { modelsExpanded = !modelsExpanded }
                            .padding(horizontal = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Модели · ${activeProvider.shortName}",
                                style = MaterialTheme.typography.labelLarge
                            )
                            Text(
                                text = if (geminiConfig.primaryModel.isBlank()) {
                                    "Не указаны — нажмите, чтобы задать модель"
                                } else {
                                    buildString {
                                        append(geminiConfig.primaryModel)
                                        if (geminiConfig.fallbackModel.isNotBlank()) {
                                            append(" · запасная: ")
                                            append(geminiConfig.fallbackModel)
                                        }
                                    }
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Icon(
                            imageVector = if (modelsExpanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                            contentDescription = if (modelsExpanded) "Скрыть настройки моделей" else "Показать настройки моделей",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    AnimatedVisibility(visible = modelsExpanded) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            OutlinedTextField(
                                value = primaryModelDraft,
                                onValueChange = { primaryModelDraft = it },
                                label = { Text("Основная модель") },
                                placeholder = {
                                    Text(
                                        activeProvider.defaultPrimaryModel.ifBlank { "например, llama-3.3-70b" }
                                    )
                                },
                                singleLine = true,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("ai_primary_model_input")
                            )
                            OutlinedTextField(
                                value = fallbackModelDraft,
                                onValueChange = { fallbackModelDraft = it },
                                label = { Text("Запасная модель (опционально)") },
                                placeholder = {
                                    Text(
                                        activeProvider.defaultFallbackModel.ifBlank { "оставьте пустым или укажите вторую" }
                                    )
                                },
                                singleLine = true,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("ai_fallback_model_input")
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                OutlinedButton(
                                    onClick = {
                                        geminiSettingsStore.saveModels(
                                            primaryModelDraft,
                                            fallbackModelDraft,
                                            activeProvider
                                        )
                                        viewModel.showToast("Модели ${activeProvider.shortName} сохранены.")
                                    },
                                    shape = RoundedCornerShape(12.dp),
                                    modifier = Modifier
                                        .weight(1f)
                                        .heightIn(min = 48.dp)
                                        .testTag("save_ai_models_button")
                                ) {
                                    Text("Сохранить модели")
                                }
                                if (activeProvider != AiProvider.CUSTOM) {
                                    TextButton(
                                        onClick = {
                                            geminiSettingsStore.resetModelsToDefault(activeProvider)
                                            viewModel.showToast("Модели сброшены по умолчанию.")
                                        },
                                        modifier = Modifier
                                            .heightIn(min = 48.dp)
                                            .testTag("reset_ai_models_button")
                                    ) {
                                        Text("Сбросить")
                                    }
                                }
                            }
                        }
                    }

                    if (activeProvider != AiProvider.GEMINI && AiProvider.GEMINI in geminiConfig.configuredProviders) {
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = "Ключ Gemini сохранён отдельно — его можно также использовать в блоке «Нейро-диктор» ниже.",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.secondary
                        )
                    }
                }
            }

            // Dedicated Neural TTS provider card (Gemini, OpenRouter fish-audio/s3-pro:free, OpenAI, custom /audio/speech)
            NeuralTtsSettingsCard(
                geminiSettingsStore = geminiSettingsStore,
                companionService = companionService,
                onShowMessage = { msg -> viewModel.showToast(msg) }
            )

            // Theme selector
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(18.dp)) {
                    Text("Тема оформления", style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "Применяется к библиотеке и экрану чтения",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(14.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        ReaderTheme.entries.forEach { theme ->
                            val swatch = when (theme) {
                                ReaderTheme.PAPER -> PaperBg
                                ReaderTheme.SEPIA -> SepiaBg
                                ReaderTheme.NIGHT -> NightBg
                                ReaderTheme.OLED -> OledBg
                            }
                            val selected = settings.readerTheme == theme
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(14.dp))
                                    .clickable { viewModel.updateSettings { it.copy(theme = theme.name) } }
                                    .padding(vertical = 8.dp)
                                    .testTag("profile_theme_${theme.name.lowercase()}")
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(44.dp)
                                        .clip(CircleShape)
                                        .background(swatch)
                                        .border(
                                            width = if (selected) 2.5.dp else 1.dp,
                                            color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
                                            shape = CircleShape
                                        )
                                )
                                Spacer(Modifier.height(6.dp))
                                Text(
                                    text = theme.label,
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                    color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
                                )
                            }
                        }
                    }
                }
            }

            // Default font
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(18.dp)) {
                    Text("Шрифт для чтения", style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.height(10.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        ReaderFont.entries.forEach { font ->
                            val selected = settings.readerFont == font
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerLowest,
                                modifier = Modifier
                                    .weight(1f)
                                    .height(48.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .clickable { viewModel.updateSettings { it.copy(fontFamily = font.name) } }
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Text(
                                        text = font.label.take(8),
                                        fontFamily = font.toFontFamily(),
                                        fontSize = 12.sp,
                                        color = if (selected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // Default translation target language
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(18.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            Icons.Rounded.Translate,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(Modifier.width(8.dp))
                        Text("Язык перевода в словаре", style = MaterialTheme.typography.titleMedium)
                    }
                    Spacer(Modifier.height(10.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        TRANSLATION_LANGS.take(3).forEach { lang ->
                            FilterChip(
                                selected = settings.targetLanguage == lang,
                                onClick = { viewModel.updateSettings { it.copy(targetLanguage = lang) } },
                                label = { Text(lang) }
                            )
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        TRANSLATION_LANGS.drop(3).forEach { lang ->
                            FilterChip(
                                selected = settings.targetLanguage == lang,
                                onClick = { viewModel.updateSettings { it.copy(targetLanguage = lang) } },
                                label = { Text(lang) }
                            )
                        }
                    }
                }
            }

            // Local storage card
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Локальное хранилище книг", style = MaterialTheme.typography.titleMedium)
                            Text(
                                text = "Книги: ${formatFileSize(storageBytes)} • аудио-кэш: ${formatFileSize(ttsCacheBytes)} • аудиоглавы: ${formatFileSize(audiobooksBytes)}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        OutlinedButton(
                            onClick = {
                                companionStore?.clearTtsCache()
                                ttsCacheBytes = 0L
                                viewModel.clearTempCache()
                            },
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) {
                            Icon(Icons.Rounded.CleaningServices, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Кэш")
                        }
                    }
                    if (audiobookStore != null && audiobooksBytes > 0L) {
                        OutlinedButton(
                            onClick = {
                                audiobookStore.clearAllAudiobooks()
                                audiobooksBytes = 0L
                                viewModel.showToast("Все сохранённые аудиоглавы удалены.")
                            },
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .testTag("clear_all_audiobooks_button")
                        ) {
                            Text("Удалить сохранённые аудиоглавы (${formatFileSize(audiobooksBytes)})")
                        }
                    }
                }
            }

            Spacer(Modifier.height(16.dp))
        }
    }
}

@Composable
private fun PerkRow(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    text: String
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(18.dp)
        )
        Spacer(Modifier.width(10.dp))
        Text(
            text = text,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

private fun formatFileSize(bytes: Long): String {
    return when {
        bytes < 1024 -> "$bytes Б"
        bytes < 1024 * 1024 -> "${bytes / 1024} КБ"
        else -> String.format("%.1f МБ", bytes / (1024.0 * 1024.0))
    }
}
