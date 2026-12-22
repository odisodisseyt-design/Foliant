package com.example.engine

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.Log
import androidx.core.content.FileProvider
import com.example.BuildConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

private const val TAG = "GitHubUpdateManager"
private const val PREFS_NAME = "foliant_update_settings"
private const val KEY_CUSTOM_REPO = "github_repo_override"
private const val UPDATES_DIR = "updates"
private const val APK_FILE_NAME = "foliant-update.apk"

/**
 * Set your public GitHub repository here in "owner/repo" format (e.g. "ivanov/foliant-reader").
 * When left blank, the user can enter "owner/repo" directly inside the Profile update card.
 */
const val GITHUB_RELEASES_REPO = ""

private val ALLOWED_GITHUB_HOSTS = setOf(
    "api.github.com",
    "github.com",
    "objects.githubusercontent.com",
    "release-assets.githubusercontent.com"
)

private val REPO_SLUG_REGEX = Regex("^[A-Za-z0-9._-]+/[A-Za-z0-9._-]+$")

data class GitHubReleaseInfo(
    val tagName: String,
    val versionName: String,
    val title: String,
    val changelog: String,
    val apkDownloadUrl: String,
    val apkFileName: String,
    val apkSizeBytes: Long,
    val sha256Digest: String?
)

sealed class AppUpdateState {
    data object Idle : AppUpdateState()
    data object NeedsRepo : AppUpdateState()
    data object Checking : AppUpdateState()
    data class UpToDate(val currentVersion: String, val latestTag: String) : AppUpdateState()
    data class UpdateAvailable(val release: GitHubReleaseInfo, val currentVersion: String) : AppUpdateState()
    data class Downloading(
        val release: GitHubReleaseInfo,
        val bytesRead: Long,
        val totalBytes: Long
    ) : AppUpdateState()
    data class ReadyToInstall(val release: GitHubReleaseInfo, val apkFile: File) : AppUpdateState()
    data class PermissionRequired(val release: GitHubReleaseInfo, val apkFile: File) : AppUpdateState()
    data class Error(val message: String) : AppUpdateState()
}

/**
 * Checks public GitHub Releases over HTTPS, validates download hosts and optional SHA-256
 * digest, downloads the APK into cacheDir/updates/, and launches Android's package installer.
 */
class GitHubUpdateManager(context: Context) {

    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val updatesDir = File(appContext.cacheDir, UPDATES_DIR).apply { mkdirs() }

    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    private var activeJob: Job? = null

    private val _state = MutableStateFlow<AppUpdateState>(AppUpdateState.Idle)
    val state: StateFlow<AppUpdateState> = _state.asStateFlow()

    val isRepoHardcoded: Boolean
        get() = GITHUB_RELEASES_REPO.isNotBlank()

    fun currentVersionName(): String = BuildConfig.VERSION_NAME

    fun getEffectiveRepo(): String {
        val hardcoded = normalizeRepoSlug(GITHUB_RELEASES_REPO)
        if (hardcoded.isNotBlank()) return hardcoded
        return normalizeRepoSlug(prefs.getString(KEY_CUSTOM_REPO, "").orEmpty())
    }

    fun saveCustomRepo(rawInput: String): Boolean {
        val slug = normalizeRepoSlug(rawInput)
        if (slug.isEmpty()) {
            prefs.edit().remove(KEY_CUSTOM_REPO).apply()
            _state.value = AppUpdateState.NeedsRepo
            return false
        }
        if (!REPO_SLUG_REGEX.matches(slug)) {
            _state.value = AppUpdateState.Error("Укажите репозиторий в формате owner/repo (например, ivanov/foliant).")
            return false
        }
        prefs.edit().putString(KEY_CUSTOM_REPO, slug).apply()
        _state.value = AppUpdateState.Idle
        return true
    }

    fun checkForUpdates(repoOverride: String? = null) {
        activeJob?.cancel()
        val repo = if (!repoOverride.isNullOrBlank()) {
            val normalized = normalizeRepoSlug(repoOverride)
            if (!REPO_SLUG_REGEX.matches(normalized)) {
                _state.value = AppUpdateState.Error("Некорректный формат репозитория. Нужно: owner/repo.")
                return
            }
            if (!isRepoHardcoded) {
                prefs.edit().putString(KEY_CUSTOM_REPO, normalized).apply()
            }
            normalized
        } else {
            getEffectiveRepo()
        }

        if (repo.isBlank()) {
            _state.value = AppUpdateState.NeedsRepo
            return
        }

        _state.value = AppUpdateState.Checking
        activeJob = scope.launch {
            try {
                val url = "https://api.github.com/repos/$repo/releases/latest"
                val req = Request.Builder()
                    .url(url)
                    .addHeader("Accept", "application/vnd.github+json")
                    .addHeader("User-Agent", "Foliant-Android/${BuildConfig.VERSION_NAME}")
                    .get()
                    .build()

                val jsonText = httpClient.newCall(req).execute().use { resp ->
                    when {
                        resp.code == 404 -> throw IOException("Релизы не найдены в $repo. Проверьте имя репозитория и наличие опубликованного Release.")
                        resp.code == 403 -> throw IOException("GitHub ограничил число запросов (403). Попробуйте через несколько минут.")
                        !resp.isSuccessful -> throw IOException("Ошибка GitHub API (${resp.code}).")
                    }
                    resp.body?.string().orEmpty()
                }

                val release = parseLatestRelease(jsonText)
                val current = BuildConfig.VERSION_NAME
                if (compareSemanticVersions(release.versionName, current) > 0) {
                    _state.value = AppUpdateState.UpdateAvailable(release, current)
                } else {
                    _state.value = AppUpdateState.UpToDate(current, release.tagName)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Update check failed", e)
                _state.value = AppUpdateState.Error(e.localizedMessage ?: "Не удалось проверить обновления.")
            }
        }
    }

    fun downloadUpdate(release: GitHubReleaseInfo) {
        activeJob?.cancel()
        if (!isAllowedHttpsUrl(release.apkDownloadUrl)) {
            _state.value = AppUpdateState.Error("Заблокирован небезопасный адрес загрузки APK.")
            return
        }

        _state.value = AppUpdateState.Downloading(release, 0L, release.apkSizeBytes)
        activeJob = scope.launch {
            val tmpFile = File(updatesDir, "$APK_FILE_NAME.part")
            val finalFile = File(updatesDir, APK_FILE_NAME)
            try {
                if (tmpFile.exists()) tmpFile.delete()
                if (finalFile.exists()) finalFile.delete()

                val req = Request.Builder()
                    .url(release.apkDownloadUrl)
                    .addHeader("Accept", "application/octet-stream")
                    .addHeader("User-Agent", "Foliant-Android/${BuildConfig.VERSION_NAME}")
                    .get()
                    .build()

                val digest = if (!release.sha256Digest.isNullOrBlank()) {
                    MessageDigest.getInstance("SHA-256")
                } else null

                httpClient.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) {
                        throw IOException("Не удалось скачать APK (HTTP ${resp.code}).")
                    }
                    val finalUrl = resp.request.url.toString()
                    if (!isAllowedHttpsUrl(finalUrl)) {
                        throw IOException("Небезопасный редирект при скачивании APK.")
                    }
                    val body = resp.body ?: throw IOException("Пустой ответ при загрузке APK.")
                    val total = if (body.contentLength() > 0L) body.contentLength() else release.apkSizeBytes

                    body.byteStream().use { input ->
                        FileOutputStream(tmpFile).use { output ->
                            val buffer = ByteArray(16 * 1024)
                            var totalRead = 0L
                            var lastNotify = 0L
                            while (currentCoroutineContext().isActive) {
                                val read = input.read(buffer)
                                if (read == -1) break
                                output.write(buffer, 0, read)
                                digest?.update(buffer, 0, read)
                                totalRead += read
                                val now = System.currentTimeMillis()
                                if (now - lastNotify >= 120L || (total > 0 && totalRead >= total)) {
                                    lastNotify = now
                                    _state.value = AppUpdateState.Downloading(release, totalRead, total)
                                }
                            }
                            output.flush()
                        }
                    }
                }

                if (!currentCoroutineContext().isActive) {
                    tmpFile.delete()
                    return@launch
                }

                if (tmpFile.length() < 10_000L) {
                    tmpFile.delete()
                    throw IOException("Скачанный файл повреждён или слишком мал.")
                }

                if (digest != null && !release.sha256Digest.isNullOrBlank()) {
                    val actualHex = digest.digest().joinToString("") { "%02x".format(it) }
                    val expectedHex = release.sha256Digest.removePrefix("sha256:").trim().lowercase()
                    if (actualHex != expectedHex) {
                        tmpFile.delete()
                        throw IOException("Контрольная сумма SHA-256 APK не совпала. Установка отменена.")
                    }
                }

                if (!tmpFile.renameTo(finalFile)) {
                    tmpFile.copyTo(finalFile, overwrite = true)
                    tmpFile.delete()
                }
                _state.value = AppUpdateState.ReadyToInstall(release, finalFile)
            } catch (e: CancellationException) {
                tmpFile.delete()
                _state.value = AppUpdateState.UpdateAvailable(release, BuildConfig.VERSION_NAME)
                throw e
            } catch (e: Exception) {
                tmpFile.delete()
                Log.w(TAG, "APK download failed", e)
                _state.value = AppUpdateState.Error(e.localizedMessage ?: "Ошибка загрузки обновления.")
            }
        }
    }

    fun cancelDownload() {
        activeJob?.cancel()
        activeJob = null
    }

    fun installDownloadedApk(activityContext: Context, release: GitHubReleaseInfo, apkFile: File): Boolean {
        if (!apkFile.exists()) {
            _state.value = AppUpdateState.Error("Файл обновления не найден. Скачайте его заново.")
            return false
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !activityContext.packageManager.canRequestPackageInstalls()) {
            _state.value = AppUpdateState.PermissionRequired(release, apkFile)
            val settingsIntent = Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${activityContext.packageName}")
            ).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            runCatching { activityContext.startActivity(settingsIntent) }
            return false
        }
        return runCatching {
            val uri = FileProvider.getUriForFile(
                activityContext,
                "${activityContext.packageName}.fileprovider",
                apkFile
            )
            val installIntent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            activityContext.startActivity(installIntent)
            _state.value = AppUpdateState.ReadyToInstall(release, apkFile)
            true
        }.getOrElse { e ->
            Log.e(TAG, "Failed to launch APK installer", e)
            _state.value = AppUpdateState.Error("Не удалось открыть установщик: ${e.localizedMessage}")
            false
        }
    }

    fun clearCachedApk() {
        runCatching {
            updatesDir.listFiles()?.forEach { it.delete() }
        }
    }

    private fun parseLatestRelease(jsonText: String): GitHubReleaseInfo {
        val root = JSONObject(jsonText)
        val tag = root.optString("tag_name").trim()
        if (tag.isEmpty()) throw IOException("У последнего релиза нет тега версии.")
        val version = tag.removePrefix("v").removePrefix("V").trim()
        val title = root.optString("name").trim().ifBlank { "Версия $tag" }
        val body = root.optString("body").trim()

        val assets = root.optJSONArray("assets")
            ?: throw IOException("В релизе $tag нет прикреплённого APK-файла.")

        var bestAsset: JSONObject? = null
        for (i in 0 until assets.length()) {
            val item = assets.optJSONObject(i) ?: continue
            val name = item.optString("name").lowercase()
            if (!name.endsWith(".apk")) continue
            if (bestAsset == null) {
                bestAsset = item
            } else {
                val bestName = bestAsset.optString("name").lowercase()
                val isPreferred = name.contains("universal") || name.contains("arm64") || name.contains("release")
                val bestPreferred = bestName.contains("universal") || bestName.contains("arm64") || bestName.contains("release")
                if (isPreferred && !bestPreferred) bestAsset = item
            }
        }

        val chosen = bestAsset ?: throw IOException("В релизе $tag не найден файл .apk.")
        val dlUrl = chosen.optString("browser_download_url").trim()
        if (!isAllowedHttpsUrl(dlUrl)) {
            throw IOException("Неподдерживаемая ссылка на APK в релизе $tag.")
        }
        val rawDigest = chosen.optString("digest", "").takeIf { it.startsWith("sha256:", ignoreCase = true) }

        return GitHubReleaseInfo(
            tagName = tag,
            versionName = version,
            title = title,
            changelog = body.take(1600),
            apkDownloadUrl = dlUrl,
            apkFileName = chosen.optString("name", APK_FILE_NAME),
            apkSizeBytes = chosen.optLong("size", 0L),
            sha256Digest = rawDigest
        )
    }

    private fun isAllowedHttpsUrl(rawUrl: String): Boolean {
        val uri = runCatching { Uri.parse(rawUrl) }.getOrNull() ?: return false
        if (!uri.scheme.equals("https", ignoreCase = true)) return false
        val host = uri.host?.lowercase() ?: return false
        return host in ALLOWED_GITHUB_HOSTS || host.endsWith(".githubusercontent.com")
    }

    private fun normalizeRepoSlug(raw: String): String {
        val trimmed = raw.trim()
            .removePrefix("https://github.com/")
            .removePrefix("http://github.com/")
            .removePrefix("github.com/")
            .removeSuffix(".git")
            .trim('/')
        return trimmed
    }

    fun release() {
        activeJob?.cancel()
    }
}

internal fun compareSemanticVersions(remote: String, current: String): Int {
    val cleanRemote = remote.removePrefix("v").removePrefix("V").substringBefore("-").substringBefore("+")
    val cleanCurrent = current.removePrefix("v").removePrefix("V").substringBefore("-").substringBefore("+")
    val rParts = cleanRemote.split('.').map { it.filter(Char::isDigit).toIntOrNull() ?: 0 }
    val cParts = cleanCurrent.split('.').map { it.filter(Char::isDigit).toIntOrNull() ?: 0 }
    val maxLen = maxOf(rParts.size, cParts.size)
    for (i in 0 until maxLen) {
        val r = rParts.getOrElse(i) { 0 }
        val c = cParts.getOrElse(i) { 0 }
        if (r != c) return r.compareTo(c)
    }
    return 0
}
