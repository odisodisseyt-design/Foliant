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
import androidx.compose.material.icons.rounded.Computer
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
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
import com.example.data.DEFAULT_QWEN_MODELS
import com.example.data.QWEN_MODEL_BASE_1_7B
import com.example.data.QwenTtsServerClient
import com.example.data.RemoteModelStatus
import kotlinx.coroutines.launch

/**
 * Control card for monitoring GPU/VRAM usage and loading/unloading Qwen3-TTS models
 * on the user's PC companion server over Tailscale or LAN.
 */
@Composable
fun PcServerControlCard(
    qwenClient: QwenTtsServerClient,
    customBaseUrl: String = "",
    explicitApiKey: String = "",
    preferredModelId: String = QWEN_MODEL_BASE_1_7B,
    onModelSelected: ((String) -> Unit)? = null,
    onStatusUpdated: ((RemoteModelStatus) -> Unit)? = null,
    onShowMessage: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val scope = rememberCoroutineScope()
    var status by remember { mutableStateOf<RemoteModelStatus?>(null) }
    var selectedModelId by remember(preferredModelId) { mutableStateOf(preferredModelId.ifBlank { QWEN_MODEL_BASE_1_7B }) }
    var isRefreshing by remember { mutableStateOf(false) }
    var isMutating by remember { mutableStateOf(false) }
    var errorText by remember { mutableStateOf<String?>(null) }

    fun refresh() {
        if (isRefreshing || isMutating) return
        scope.launch {
            isRefreshing = true
            errorText = null
            val res = qwenClient.fetchModelStatus(customBaseUrl, explicitApiKey)
            isRefreshing = false
            res.onSuccess { st ->
                status = st
                onStatusUpdated?.invoke(st)
            }.onFailure { err ->
                errorText = err.localizedMessage ?: "Не удалось связаться с ПК-сервером."
            }
        }
    }

    LaunchedEffect(customBaseUrl) {
        if (customBaseUrl.isNotBlank()) {
            refresh()
        }
    }

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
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
                    Icons.Rounded.Computer,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp)
                )
                Spacer(Modifier.width(8.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Сервер и модели на ПК",
                        style = MaterialTheme.typography.titleSmall
                    )
                    val subtitle = when {
                        isMutating -> "Применяем изменение в VRAM…"
                        isRefreshing -> "Проверяем состояние сервера…"
                        errorText != null -> errorText.orEmpty()
                        status == null -> "Нажмите «Обновить», чтобы проверить ПК"
                        status?.extendedApiSupported == false -> "Базовый сервер /audio/speech (без управления VRAM)"
                        status?.isModelLoaded == true -> "В VRAM: ${status!!.activeModelLabel()} · ${status!!.busyState}"
                        else -> "Онлайн · модель не загружена (VRAM свободна)"
                    }
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = when {
                            errorText != null -> MaterialTheme.colorScheme.error
                            status?.isModelLoaded == true -> MaterialTheme.colorScheme.secondary
                            else -> MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                IconButton(
                    onClick = { refresh() },
                    enabled = !isRefreshing && !isMutating,
                    modifier = Modifier.testTag("pc_server_refresh_button")
                ) {
                    if (isRefreshing) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                    } else {
                        Icon(Icons.Rounded.Refresh, contentDescription = "Обновить статус ПК-сервера")
                    }
                }
            }

            val st = status
            if (st != null && st.extendedApiSupported) {
                if (st.vramTotalMb > 0) {
                    val used = st.vramUsedMb.coerceAtLeast(0)
                    val total = st.vramTotalMb.coerceAtLeast(1)
                    val frac = (used.toFloat() / total.toFloat()).coerceIn(0f, 1f)
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    Icons.Rounded.Memory,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(14.dp)
                                )
                                Spacer(Modifier.width(4.dp))
                                Text(
                                    text = st.gpuName.ifBlank { "GPU VRAM" },
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Text(
                                text = "$used / $total МБ",
                                style = MaterialTheme.typography.labelSmall,
                                color = if (frac > 0.88f) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        LinearProgressIndicator(
                            progress = { frac },
                            modifier = Modifier.fillMaxWidth().height(5.dp)
                        )
                    }
                }

                val models = st.availableModels.ifEmpty { DEFAULT_QWEN_MODELS }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    models.forEach { m ->
                        val isLoaded = st.activeModelId == m.id
                        val isSelected = selectedModelId == m.id
                        FilterChip(
                            selected = isSelected,
                            onClick = {
                                selectedModelId = m.id
                                onModelSelected?.invoke(m.id)
                            },
                            label = {
                                Text(
                                    text = if (m.vramEstimate.isNotBlank()) "${m.label} (${m.vramEstimate})" else m.label,
                                    maxLines = 1
                                )
                            },
                            leadingIcon = if (isLoaded) {
                                {
                                    Icon(
                                        Icons.Rounded.CheckCircle,
                                        contentDescription = "Загружена",
                                        tint = MaterialTheme.colorScheme.secondary,
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            } else null,
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("pc_model_chip_${m.id}")
                        )
                    }
                }

                models.firstOrNull { it.id == selectedModelId }?.hint?.takeIf { it.isNotBlank() }?.let { hint ->
                    Text(
                        text = hint,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = {
                            if (isMutating) return@Button
                            scope.launch {
                                isMutating = true
                                errorText = null
                                val res = qwenClient.loadModel(selectedModelId, customBaseUrl, explicitApiKey)
                                isMutating = false
                                res.onSuccess { updated ->
                                    status = updated
                                    onStatusUpdated?.invoke(updated)
                                    onShowMessage("Загружена модель: ${updated.activeModelLabel()}")
                                }.onFailure { err ->
                                    val msg = err.localizedMessage ?: "Не удалось загрузить модель."
                                    errorText = msg
                                    onShowMessage(msg)
                                }
                            }
                        },
                        enabled = !isMutating && !st.isBusy,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .testTag("pc_load_model_button")
                    ) {
                        if (isMutating) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp,
                                color = MaterialTheme.colorScheme.onPrimary
                            )
                            Spacer(Modifier.width(6.dp))
                            Text("Загрузка…")
                        } else {
                            Text(if (st.activeModelId == selectedModelId) "Перезагрузить" else "Загрузить")
                        }
                    }

                    OutlinedButton(
                        onClick = {
                            if (isMutating) return@OutlinedButton
                            scope.launch {
                                isMutating = true
                                errorText = null
                                val res = qwenClient.unloadModel(customBaseUrl, explicitApiKey)
                                isMutating = false
                                res.onSuccess { updated ->
                                    status = updated
                                    onStatusUpdated?.invoke(updated)
                                    onShowMessage("Модель выгружена — VRAM освобождена.")
                                }.onFailure { err ->
                                    val msg = err.localizedMessage ?: "Не удалось выгрузить модель."
                                    errorText = msg
                                    onShowMessage(msg)
                                }
                            }
                        },
                        enabled = !isMutating && st.isModelLoaded,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("pc_unload_model_button")
                    ) {
                        Icon(Icons.Rounded.PowerSettingsNew, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Выгрузить")
                    }
                }
            } else if (st == null && customBaseUrl.isBlank()) {
                Text(
                    text = "Укажите Tailscale-адрес ПК (например, https://имя-пк.tailnet.ts.net/v1) в настройках выше.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}
