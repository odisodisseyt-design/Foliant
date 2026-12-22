package com.example.ui.screens

import androidx.compose.animation.AnimatedVisibility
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.InstallMobile
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.engine.AppUpdateState
import com.example.engine.GitHubUpdateManager
import java.util.Locale

@Composable
fun AppUpdateCard(
    updateManager: GitHubUpdateManager,
    onShowMessage: (String) -> Unit
) {
    val context = LocalContext.current
    val state by updateManager.state.collectAsState()
    var repoDraft by remember { mutableStateOf(updateManager.getEffectiveRepo()) }
    var showRepoEditor by remember { mutableStateOf(!updateManager.isRepoHardcoded && repoDraft.isBlank()) }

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
                Icon(
                    Icons.Rounded.SystemUpdate,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(22.dp)
                )
                Spacer(Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text("Обновления приложения", style = MaterialTheme.typography.titleMedium)
                    val repoLabel = updateManager.getEffectiveRepo().ifBlank { "репозиторий не указан" }
                    Text(
                        text = "Версия ${updateManager.currentVersionName()} · GitHub: $repoLabel",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            AnimatedVisibility(visible = showRepoEditor && !updateManager.isRepoHardcoded) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = repoDraft,
                        onValueChange = { repoDraft = it },
                        label = { Text("GitHub-репозиторий (owner/repo)") },
                        placeholder = { Text("например, username/foliant") },
                        singleLine = true,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("github_repo_input")
                    )
                    Text(
                        text = "Используются публичные релизы GitHub Releases (.apk). Постоянный репозиторий можно также вшить в константу GITHUB_RELEASES_REPO.",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            when (val st = state) {
                AppUpdateState.Idle -> Unit
                AppUpdateState.NeedsRepo -> {
                    Text(
                        text = "Укажите репозиторий owner/repo, чтобы проверять и скачивать свежие APK с GitHub.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                AppUpdateState.Checking -> {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                        Text("Проверяем последний релиз на GitHub…", style = MaterialTheme.typography.bodySmall)
                    }
                }
                is AppUpdateState.UpToDate -> {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            Icons.Rounded.CheckCircle,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.secondary,
                            modifier = Modifier.size(18.dp)
                        )
                        Text(
                            text = "Установлена актуальная версия (${st.currentVersion}). Последний релиз: ${st.latestTag}.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.secondary
                        )
                    }
                }
                is AppUpdateState.UpdateAvailable -> {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                text = "Доступна версия ${st.release.versionName} (${st.release.tagName})",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onPrimaryContainer
                            )
                            val sizeLabel = formatUpdateSize(st.release.apkSizeBytes)
                            Text(
                                text = "Файл: ${st.release.apkFileName} · $sizeLabel" +
                                    if (!st.release.sha256Digest.isNullOrBlank()) " · SHA-256" else "",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onPrimaryContainer
                            )
                            if (st.release.changelog.isNotBlank()) {
                                Text(
                                    text = st.release.changelog,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer
                                )
                            }
                            Button(
                                onClick = { updateManager.downloadUpdate(st.release) },
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp)
                                    .testTag("download_update_button")
                            ) {
                                Icon(Icons.Rounded.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Скачать и установить")
                            }
                        }
                    }
                }
                is AppUpdateState.Downloading -> {
                    val frac = if (st.totalBytes > 0L) {
                        (st.bytesRead.toFloat() / st.totalBytes.toFloat()).coerceIn(0f, 1f)
                    } else 0f
                    val pct = (frac * 100f).toInt()
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = if (st.totalBytes > 0L) {
                                "Загрузка ${st.release.tagName}: $pct% (${formatUpdateSize(st.bytesRead)} / ${formatUpdateSize(st.totalBytes)})"
                            } else {
                                "Загрузка ${st.release.tagName}: ${formatUpdateSize(st.bytesRead)}"
                            },
                            style = MaterialTheme.typography.bodySmall
                        )
                        LinearProgressIndicator(
                            progress = { frac },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(6.dp)
                        )
                        OutlinedButton(
                            onClick = { updateManager.cancelDownload() },
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("cancel_update_download_button")
                        ) {
                            Icon(Icons.Rounded.Close, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Отменить загрузку")
                        }
                    }
                }
                is AppUpdateState.ReadyToInstall -> {
                    Button(
                        onClick = {
                            val ok = updateManager.installDownloadedApk(context, st.release, st.apkFile)
                            if (ok) onShowMessage("Открыт системный установщик обновления.")
                        },
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag("install_update_button")
                    ) {
                        Icon(Icons.Rounded.InstallMobile, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Установить ${st.release.tagName}")
                    }
                }
                is AppUpdateState.PermissionRequired -> {
                    Text(
                        text = "Разрешите установку из «Фолианта» в открывшемся системном окне, затем вернитесь и нажмите кнопку ниже.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Button(
                        onClick = { updateManager.installDownloadedApk(context, st.release, st.apkFile) },
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag("retry_install_update_button")
                    ) {
                        Icon(Icons.Rounded.InstallMobile, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Продолжить установку")
                    }
                }
                is AppUpdateState.Error -> {
                    Text(
                        text = st.message,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = {
                        if (!updateManager.isRepoHardcoded && repoDraft.isBlank()) {
                            showRepoEditor = true
                            onShowMessage("Введите репозиторий owner/repo.")
                        } else {
                            updateManager.checkForUpdates(if (showRepoEditor) repoDraft else null)
                        }
                    },
                    enabled = state !is AppUpdateState.Checking && state !is AppUpdateState.Downloading,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag("check_updates_button")
                ) {
                    Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Проверить обновления")
                }
                if (!updateManager.isRepoHardcoded) {
                    OutlinedButton(
                        onClick = { showRepoEditor = !showRepoEditor },
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("toggle_repo_editor_button")
                    ) {
                        Text(if (showRepoEditor) "Скрыть" else "Репо")
                    }
                }
            }
        }
    }
}

private fun formatUpdateSize(bytes: Long): String = when {
    bytes <= 0L -> "размер не указан"
    bytes < 1024L -> "$bytes Б"
    bytes < 1024L * 1024L -> "${bytes / 1024L} КБ"
    else -> String.format(Locale.ROOT, "%.1f МБ", bytes / (1024.0 * 1024.0))
}
