package com.example.engine

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.MediaMetadata
import android.media.MediaPlayer
import android.media.PlaybackParams
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import androidx.core.content.ContextCompat
import com.example.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

private const val TAG_AUDIO_SVC = "AudiobookPlaybackSvc"
private const val CHANNEL_ID = "foliant_audiobook_playback"
private const val NOTIFICATION_ID = 4102

val AUDIOBOOK_SPEED_PRESETS = listOf(0.75f, 1.0f, 1.25f, 1.5f, 1.75f, 2.0f)
val AUDIOBOOK_SLEEP_PRESETS_MIN = listOf(10, 20, 30, 45, 60)

data class AudiobookPlaybackState(
    val active: Boolean = false,
    val bookId: String = "",
    val bookTitle: String = "",
    val chapterIndex: Int = -1,
    val chapterTitle: String = "",
    val isPlaying: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val speed: Float = 1.0f,
    val sleepTimerMinutes: Int? = null,
    val sleepRemainingSeconds: Int? = null,
    val stopAtChapterEnd: Boolean = false,
    val errorMessage: String? = null
)

/**
 * Foreground mediaPlayback service for listening to saved offline audiobook chapters
 * with screen-off playback, MediaSession / lock-screen controls, 0.75–2.0x pitch-preserved
 * speed, sleep timer, auto-advance across ready chapters, and persistent position bookmarks.
 */
class AudiobookPlaybackService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var audiobookStore: AudiobookLibraryStore
    private var mediaSession: MediaSession? = null
    private var mediaPlayer: MediaPlayer? = null
    private var tickerJob: Job? = null
    private var sleepJob: Job? = null
    private var lastSavedAtMs: Long = 0L

    override fun onCreate() {
        super.onCreate()
        audiobookStore = AudiobookLibraryStore(applicationContext)
        createNotificationChannel()
        mediaSession = MediaSession(this, "FoliantAudiobook").apply {
            setCallback(object : MediaSession.Callback() {
                override fun onPlay() = resumePlayback()
                override fun onPause() = pausePlayback()
                override fun onSeekTo(pos: Long) = seekToPosition(pos)
                override fun onSkipToNext() = skipChapter(delta = 1)
                override fun onSkipToPrevious() = skipChapter(delta = -1)
                override fun onStop() = stopAndShutdown()
            })
            isActive = true
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_PLAY_CHAPTER -> {
                val bookId = intent.getStringExtra(EXTRA_BOOK_ID).orEmpty()
                val bookTitle = intent.getStringExtra(EXTRA_BOOK_TITLE).orEmpty()
                val chIdx = intent.getIntExtra(EXTRA_CHAPTER_INDEX, 0)
                val chTitle = intent.getStringExtra(EXTRA_CHAPTER_TITLE).orEmpty()
                val resumeFromBookmark = intent.getBooleanExtra(EXTRA_RESUME_BOOKMARK, true)
                val requestedSpeed = intent.getFloatExtra(EXTRA_SPEED, _playbackState.value.speed)
                    .coerceIn(0.75f, 2.0f)
                if (bookId.isNotBlank()) {
                    startChapterPlayback(bookId, bookTitle, chIdx, chTitle, resumeFromBookmark, requestedSpeed)
                }
            }
            ACTION_TOGGLE_PLAY_PAUSE -> {
                if (_playbackState.value.isPlaying) pausePlayback() else resumePlayback()
            }
            ACTION_PAUSE -> pausePlayback()
            ACTION_RESUME -> resumePlayback()
            ACTION_SEEK -> {
                val posMs = intent.getLongExtra(EXTRA_POSITION_MS, 0L)
                seekToPosition(posMs)
            }
            ACTION_SKIP_BY -> {
                val deltaMs = intent.getLongExtra(EXTRA_DELTA_MS, 0L)
                seekToPosition(_playbackState.value.positionMs + deltaMs)
            }
            ACTION_SET_SPEED -> {
                val speed = intent.getFloatExtra(EXTRA_SPEED, 1.0f).coerceIn(0.75f, 2.0f)
                applySpeed(speed)
            }
            ACTION_SET_SLEEP -> {
                val hasMinutes = intent.hasExtra(EXTRA_SLEEP_MINUTES)
                val mins = if (hasMinutes) intent.getIntExtra(EXTRA_SLEEP_MINUTES, -1).takeIf { it > 0 } else null
                val stopEnd = intent.getBooleanExtra(EXTRA_STOP_AT_CHAPTER_END, false)
                applySleepTimer(mins, stopEnd)
            }
            ACTION_PREV_CHAPTER -> skipChapter(delta = -1)
            ACTION_NEXT_CHAPTER -> skipChapter(delta = 1)
            ACTION_STOP -> stopAndShutdown()
        }
        return START_NOT_STICKY
    }

    private fun startChapterPlayback(
        bookId: String,
        bookTitle: String,
        chapterIndex: Int,
        chapterTitle: String,
        resumeFromBookmark: Boolean,
        speed: Float
    ) {
        val file = audiobookStore.getSavedChapterAudioFile(bookId, chapterIndex)
        if (file == null || !file.exists()) {
            _playbackState.update {
                it.copy(
                    errorMessage = "Аудиофайл главы ${chapterIndex + 1} не найден.",
                    isPlaying = false
                )
            }
            if (!_playbackState.value.active) stopSelf()
            return
        }

        // Save position of previously active chapter before switching
        saveCurrentPositionBookmark()
        releasePlayer()

        val manifest = audiobookStore.loadChapterManifest(bookId, chapterIndex)
        val resolvedTitle = chapterTitle.ifBlank { manifest?.title ?: "Глава ${chapterIndex + 1}" }
        val startPosMs = if (resumeFromBookmark) {
            val saved = manifest?.lastPositionMs ?: 0L
            val knownDur = manifest?.durationMs ?: 0L
            if (knownDur > 5_000L && saved >= knownDur - 2_000L) 0L else saved
        } else {
            0L
        }

        runCatching {
            val player = MediaPlayer().apply {
                setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                setWakeMode(applicationContext, PowerManager.PARTIAL_WAKE_LOCK)
                setDataSource(file.absolutePath)
                setOnPreparedListener { mp ->
                    val dur = mp.duration.toLong().coerceAtLeast(0L)
                    val clampedStart = startPosMs.coerceIn(0L, (dur - 500L).coerceAtLeast(0L))
                    if (clampedStart > 0L) {
                        runCatching { mp.seekTo(clampedStart.toInt()) }
                    }
                    runCatching {
                        val params = mp.playbackParams ?: PlaybackParams()
                        mp.playbackParams = params.setSpeed(speed).setPitch(1.0f)
                    }
                    mp.start()
                    _playbackState.update {
                        AudiobookPlaybackState(
                            active = true,
                            bookId = bookId,
                            bookTitle = bookTitle.ifBlank { it.bookTitle },
                            chapterIndex = chapterIndex,
                            chapterTitle = resolvedTitle,
                            isPlaying = true,
                            positionMs = clampedStart,
                            durationMs = dur,
                            speed = speed,
                            sleepTimerMinutes = it.sleepTimerMinutes,
                            sleepRemainingSeconds = it.sleepRemainingSeconds,
                            stopAtChapterEnd = it.stopAtChapterEnd,
                            errorMessage = null
                        )
                    }
                    startTicker()
                    updateMediaSessionAndNotification(isForegroundStart = true)
                }
                setOnCompletionListener {
                    onChapterCompleted()
                }
                setOnErrorListener { _, what, extra ->
                    Log.w(TAG_AUDIO_SVC, "MediaPlayer error what=$what extra=$extra")
                    _playbackState.update {
                        it.copy(
                            isPlaying = false,
                            errorMessage = "Ошибка воспроизведения аудиоглавы."
                        )
                    }
                    updateMediaSessionAndNotification(isForegroundStart = false)
                    true
                }
            }
            mediaPlayer = player
            // Immediately promote to foreground to satisfy Android 14/15 startForegroundService contract
            _playbackState.update {
                it.copy(
                    active = true,
                    bookId = bookId,
                    bookTitle = bookTitle.ifBlank { it.bookTitle },
                    chapterIndex = chapterIndex,
                    chapterTitle = resolvedTitle,
                    isPlaying = false,
                    speed = speed,
                    errorMessage = null
                )
            }
            promoteForeground(buildNotification())
            player.prepareAsync()
        }.onFailure { e ->
            Log.e(TAG_AUDIO_SVC, "Failed to start chapter playback", e)
            _playbackState.update {
                it.copy(
                    active = false,
                    isPlaying = false,
                    errorMessage = e.localizedMessage ?: "Не удалось открыть аудиофайл."
                )
            }
            stopAndShutdown()
        }
    }

    private fun pausePlayback() {
        val mp = mediaPlayer ?: return
        runCatching {
            if (mp.isPlaying) mp.pause()
        }
        saveCurrentPositionBookmark()
        _playbackState.update {
            it.copy(
                isPlaying = false,
                positionMs = runCatching { mp.currentPosition.toLong() }.getOrDefault(it.positionMs)
            )
        }
        updateMediaSessionAndNotification(isForegroundStart = false)
    }

    private fun resumePlayback() {
        val mp = mediaPlayer
        if (mp == null) {
            val st = _playbackState.value
            if (st.active && st.bookId.isNotBlank() && st.chapterIndex >= 0) {
                startChapterPlayback(st.bookId, st.bookTitle, st.chapterIndex, st.chapterTitle, true, st.speed)
            }
            return
        }
        runCatching {
            val params = mp.playbackParams ?: PlaybackParams()
            mp.playbackParams = params.setSpeed(_playbackState.value.speed).setPitch(1.0f)
        }
        runCatching { mp.start() }
        _playbackState.update { it.copy(isPlaying = true, errorMessage = null) }
        startTicker()
        updateMediaSessionAndNotification(isForegroundStart = true)
    }

    private fun seekToPosition(targetMs: Long) {
        val mp = mediaPlayer ?: return
        val dur = _playbackState.value.durationMs
        val clamped = targetMs.coerceIn(0L, dur.coerceAtLeast(0L))
        runCatching { mp.seekTo(clamped.toInt()) }
        _playbackState.update { it.copy(positionMs = clamped) }
        saveCurrentPositionBookmark()
        updateMediaSessionAndNotification(isForegroundStart = false)
    }

    private fun applySpeed(speed: Float) {
        val clamped = speed.coerceIn(0.75f, 2.0f)
        mediaPlayer?.let { mp ->
            runCatching {
                val wasPlaying = mp.isPlaying
                val params = mp.playbackParams ?: PlaybackParams()
                mp.playbackParams = params.setSpeed(clamped).setPitch(1.0f)
                if (!wasPlaying && mp.isPlaying) {
                    mp.pause()
                }
            }.onFailure {
                Log.w(TAG_AUDIO_SVC, "Unable to set playback speed=$clamped", it)
            }
        }
        _playbackState.update { it.copy(speed = clamped) }
        updateMediaSessionAndNotification(isForegroundStart = false)
    }

    private fun applySleepTimer(minutes: Int?, stopAtChapterEnd: Boolean) {
        sleepJob?.cancel()
        sleepJob = null
        if (stopAtChapterEnd) {
            _playbackState.update {
                it.copy(
                    sleepTimerMinutes = null,
                    sleepRemainingSeconds = null,
                    stopAtChapterEnd = true
                )
            }
            updateMediaSessionAndNotification(isForegroundStart = false)
            return
        }
        if (minutes == null || minutes <= 0) {
            _playbackState.update {
                it.copy(
                    sleepTimerMinutes = null,
                    sleepRemainingSeconds = null,
                    stopAtChapterEnd = false
                )
            }
            updateMediaSessionAndNotification(isForegroundStart = false)
            return
        }
        val totalSec = minutes * 60
        _playbackState.update {
            it.copy(
                sleepTimerMinutes = minutes,
                sleepRemainingSeconds = totalSec,
                stopAtChapterEnd = false
            )
        }
        sleepJob = serviceScope.launch {
            var remaining = totalSec
            while (isActive && remaining > 0) {
                delay(1000L)
                remaining--
                _playbackState.update { it.copy(sleepRemainingSeconds = remaining) }
            }
            if (isActive && remaining <= 0) {
                _playbackState.update {
                    it.copy(sleepTimerMinutes = null, sleepRemainingSeconds = null)
                }
                pausePlayback()
            }
        }
        updateMediaSessionAndNotification(isForegroundStart = false)
    }

    private fun onChapterCompleted() {
        val st = _playbackState.value
        audiobookStore.saveChapterPlaybackPosition(st.bookId, st.chapterIndex, 0L, st.durationMs)

        if (st.stopAtChapterEnd) {
            _playbackState.update {
                it.copy(isPlaying = false, positionMs = it.durationMs, stopAtChapterEnd = false)
            }
            updateMediaSessionAndNotification(isForegroundStart = false)
            return
        }

        val savedIndices = audiobookStore.listSavedChapterIndices(st.bookId)
        val nextIdx = savedIndices.firstOrNull { it > st.chapterIndex }
        if (nextIdx != null) {
            val nextManifest = audiobookStore.loadChapterManifest(st.bookId, nextIdx)
            startChapterPlayback(
                bookId = st.bookId,
                bookTitle = st.bookTitle,
                chapterIndex = nextIdx,
                chapterTitle = nextManifest?.title ?: "Глава ${nextIdx + 1}",
                resumeFromBookmark = false,
                speed = st.speed
            )
        } else {
            _playbackState.update { it.copy(isPlaying = false, positionMs = it.durationMs) }
            updateMediaSessionAndNotification(isForegroundStart = false)
        }
    }

    private fun skipChapter(delta: Int) {
        val st = _playbackState.value
        if (st.bookId.isBlank()) return
        val savedIndices = audiobookStore.listSavedChapterIndices(st.bookId)
        if (savedIndices.isEmpty()) return
        val targetIdx = if (delta >= 0) {
            savedIndices.firstOrNull { it > st.chapterIndex }
        } else {
            if (st.positionMs > 5_000L) {
                seekToPosition(0L)
                return
            }
            savedIndices.lastOrNull { it < st.chapterIndex }
        } ?: return

        val targetManifest = audiobookStore.loadChapterManifest(st.bookId, targetIdx)
        startChapterPlayback(
            bookId = st.bookId,
            bookTitle = st.bookTitle,
            chapterIndex = targetIdx,
            chapterTitle = targetManifest?.title ?: "Глава ${targetIdx + 1}",
            resumeFromBookmark = false,
            speed = st.speed
        )
    }

    private fun startTicker() {
        tickerJob?.cancel()
        tickerJob = serviceScope.launch {
            while (isActive) {
                val mp = mediaPlayer
                if (mp != null && runCatching { mp.isPlaying }.getOrDefault(false)) {
                    val pos = runCatching { mp.currentPosition.toLong() }.getOrDefault(0L)
                    val dur = runCatching { mp.duration.toLong() }.getOrDefault(_playbackState.value.durationMs)
                    _playbackState.update { it.copy(positionMs = pos, durationMs = dur, isPlaying = true) }
                    val now = System.currentTimeMillis()
                    if (now - lastSavedAtMs >= 3000L) {
                        saveCurrentPositionBookmark()
                    }
                    updateMediaSessionState()
                }
                delay(500L)
            }
        }
    }

    private fun saveCurrentPositionBookmark() {
        val st = _playbackState.value
        if (st.bookId.isNotBlank() && st.chapterIndex >= 0) {
            val pos = mediaPlayer?.let { runCatching { it.currentPosition.toLong() }.getOrNull() } ?: st.positionMs
            audiobookStore.saveChapterPlaybackPosition(st.bookId, st.chapterIndex, pos, st.durationMs)
            lastSavedAtMs = System.currentTimeMillis()
        }
    }

    private fun updateMediaSessionAndNotification(isForegroundStart: Boolean) {
        updateMediaSessionState()
        val notification = buildNotification()
        if (isForegroundStart) {
            promoteForeground(notification)
        } else {
            val nm = getSystemService(NotificationManager::class.java)
            nm?.notify(NOTIFICATION_ID, notification)
        }
    }

    private fun updateMediaSessionState() {
        val session = mediaSession ?: return
        val st = _playbackState.value
        val actions = PlaybackState.ACTION_PLAY or
            PlaybackState.ACTION_PAUSE or
            PlaybackState.ACTION_PLAY_PAUSE or
            PlaybackState.ACTION_STOP or
            PlaybackState.ACTION_SEEK_TO or
            PlaybackState.ACTION_SKIP_TO_NEXT or
            PlaybackState.ACTION_SKIP_TO_PREVIOUS
        val pbState = if (st.isPlaying) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED
        session.setPlaybackState(
            PlaybackState.Builder()
                .setActions(actions)
                .setState(pbState, st.positionMs, if (st.isPlaying) st.speed else 0f)
                .build()
        )
        session.setMetadata(
            MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, st.chapterTitle.ifBlank { "Глава ${st.chapterIndex + 1}" })
                .putString(MediaMetadata.METADATA_KEY_ALBUM, st.bookTitle.ifBlank { "Фолиант" })
                .putString(MediaMetadata.METADATA_KEY_ARTIST, "Фолиант · ${st.speed}×")
                .putLong(MediaMetadata.METADATA_KEY_DURATION, st.durationMs)
                .build()
        )
    }

    private fun promoteForeground(notification: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun buildNotification(): Notification {
        val st = _playbackState.value
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val prevIntent = serviceActionIntent(ACTION_PREV_CHAPTER, 1)
        val toggleIntent = serviceActionIntent(ACTION_TOGGLE_PLAY_PAUSE, 2)
        val nextIntent = serviceActionIntent(ACTION_NEXT_CHAPTER, 3)
        val stopIntent = serviceActionIntent(ACTION_STOP, 4)

        val title = st.chapterTitle.ifBlank { "Глава ${st.chapterIndex + 1}" }
        val subtitle = buildString {
            append(st.bookTitle.ifBlank { "Фолиант" })
            append(" · ${st.speed}×")
            val sleepSec = st.sleepRemainingSeconds
            if (st.stopAtChapterEnd) {
                append(" · стоп в конце главы")
            } else if (sleepSec != null) {
                append(" · сон ${sleepSec / 60}:${(sleepSec % 60).toString().padStart(2, '0')}")
            }
        }

        val mediaStyle = Notification.MediaStyle()
            .setMediaSession(mediaSession?.sessionToken)
            .setShowActionsInCompactView(0, 1, 2)

        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }

        val playPauseIcon = if (st.isPlaying) {
            android.R.drawable.ic_media_pause
        } else {
            android.R.drawable.ic_media_play
        }
        val playPauseLabel = if (st.isPlaying) "Пауза" else "Играть"

        return builder
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle(title)
            .setContentText(subtitle)
            .setContentIntent(openIntent)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setOngoing(st.isPlaying)
            .setOnlyAlertOnce(true)
            .setStyle(mediaStyle)
            .addAction(Notification.Action.Builder(android.R.drawable.ic_media_previous, "Назад", prevIntent).build())
            .addAction(Notification.Action.Builder(playPauseIcon, playPauseLabel, toggleIntent).build())
            .addAction(Notification.Action.Builder(android.R.drawable.ic_media_next, "Вперёд", nextIntent).build())
            .addAction(Notification.Action.Builder(android.R.drawable.ic_menu_close_clear_cancel, "Стоп", stopIntent).build())
            .build()
    }

    private fun serviceActionIntent(action: String, reqCode: Int): PendingIntent =
        PendingIntent.getService(
            this,
            reqCode,
            Intent(this, AudiobookPlaybackService::class.java).setAction(action),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Воспроизведение аудиокниг",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Управление аудиокнигой на экране блокировки и в шторке уведомлений."
                setShowBadge(false)
            }
            getSystemService(NotificationManager::class.java)?.createNotificationChannel(channel)
        }
    }

    private fun releasePlayer() {
        tickerJob?.cancel()
        tickerJob = null
        mediaPlayer?.let { mp ->
            runCatching { mp.stop() }
            runCatching { mp.reset() }
            runCatching { mp.release() }
        }
        mediaPlayer = null
    }

    private fun stopAndShutdown() {
        saveCurrentPositionBookmark()
        sleepJob?.cancel()
        sleepJob = null
        releasePlayer()
        _playbackState.update {
            AudiobookPlaybackState(
                speed = it.speed
            )
        }
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        saveCurrentPositionBookmark()
        sleepJob?.cancel()
        releasePlayer()
        mediaSession?.release()
        mediaSession = null
        serviceScope.cancel()
        super.onDestroy()
    }

    companion object {
        const val ACTION_PLAY_CHAPTER = "com.example.foliant.action.PLAY_CHAPTER"
        const val ACTION_TOGGLE_PLAY_PAUSE = "com.example.foliant.action.TOGGLE_PLAY_PAUSE"
        const val ACTION_PAUSE = "com.example.foliant.action.PAUSE"
        const val ACTION_RESUME = "com.example.foliant.action.RESUME"
        const val ACTION_SEEK = "com.example.foliant.action.SEEK"
        const val ACTION_SKIP_BY = "com.example.foliant.action.SKIP_BY"
        const val ACTION_SET_SPEED = "com.example.foliant.action.SET_SPEED"
        const val ACTION_SET_SLEEP = "com.example.foliant.action.SET_SLEEP"
        const val ACTION_PREV_CHAPTER = "com.example.foliant.action.PREV_CHAPTER"
        const val ACTION_NEXT_CHAPTER = "com.example.foliant.action.NEXT_CHAPTER"
        const val ACTION_STOP = "com.example.foliant.action.STOP"

        private const val EXTRA_BOOK_ID = "book_id"
        private const val EXTRA_BOOK_TITLE = "book_title"
        private const val EXTRA_CHAPTER_INDEX = "chapter_index"
        private const val EXTRA_CHAPTER_TITLE = "chapter_title"
        private const val EXTRA_RESUME_BOOKMARK = "resume_bookmark"
        private const val EXTRA_POSITION_MS = "position_ms"
        private const val EXTRA_DELTA_MS = "delta_ms"
        private const val EXTRA_SPEED = "speed"
        private const val EXTRA_SLEEP_MINUTES = "sleep_minutes"
        private const val EXTRA_STOP_AT_CHAPTER_END = "stop_at_chapter_end"

        private val _playbackState = MutableStateFlow(AudiobookPlaybackState())
        val playbackState: StateFlow<AudiobookPlaybackState> = _playbackState.asStateFlow()

        fun playChapter(
            context: Context,
            bookId: String,
            bookTitle: String,
            chapterIndex: Int,
            chapterTitle: String,
            resumeFromBookmark: Boolean = true,
            speed: Float = _playbackState.value.speed
        ) {
            val intent = Intent(context, AudiobookPlaybackService::class.java).apply {
                action = ACTION_PLAY_CHAPTER
                putExtra(EXTRA_BOOK_ID, bookId)
                putExtra(EXTRA_BOOK_TITLE, bookTitle)
                putExtra(EXTRA_CHAPTER_INDEX, chapterIndex)
                putExtra(EXTRA_CHAPTER_TITLE, chapterTitle)
                putExtra(EXTRA_RESUME_BOOKMARK, resumeFromBookmark)
                putExtra(EXTRA_SPEED, speed.coerceIn(0.75f, 2.0f))
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun togglePlayPause(context: Context) {
            sendAction(context, ACTION_TOGGLE_PLAY_PAUSE)
        }

        fun pause(context: Context) {
            if (_playbackState.value.active) sendAction(context, ACTION_PAUSE)
        }

        fun seekTo(context: Context, positionMs: Long) {
            if (!_playbackState.value.active) return
            val intent = Intent(context, AudiobookPlaybackService::class.java).apply {
                action = ACTION_SEEK
                putExtra(EXTRA_POSITION_MS, positionMs.coerceAtLeast(0L))
            }
            runCatching { context.startService(intent) }
        }

        fun skipBy(context: Context, deltaMs: Long) {
            if (!_playbackState.value.active) return
            val intent = Intent(context, AudiobookPlaybackService::class.java).apply {
                action = ACTION_SKIP_BY
                putExtra(EXTRA_DELTA_MS, deltaMs)
            }
            runCatching { context.startService(intent) }
        }

        fun setSpeed(context: Context, speed: Float) {
            val clamped = speed.coerceIn(0.75f, 2.0f)
            _playbackState.update { it.copy(speed = clamped) }
            if (!_playbackState.value.active) return
            val intent = Intent(context, AudiobookPlaybackService::class.java).apply {
                action = ACTION_SET_SPEED
                putExtra(EXTRA_SPEED, clamped)
            }
            runCatching { context.startService(intent) }
        }

        fun setSleepTimer(context: Context, minutes: Int?, stopAtChapterEnd: Boolean) {
            if (!_playbackState.value.active) {
                _playbackState.update {
                    it.copy(
                        sleepTimerMinutes = minutes,
                        sleepRemainingSeconds = minutes?.let { m -> m * 60 },
                        stopAtChapterEnd = stopAtChapterEnd
                    )
                }
                return
            }
            val intent = Intent(context, AudiobookPlaybackService::class.java).apply {
                action = ACTION_SET_SLEEP
                if (minutes != null) putExtra(EXTRA_SLEEP_MINUTES, minutes)
                putExtra(EXTRA_STOP_AT_CHAPTER_END, stopAtChapterEnd)
            }
            runCatching { context.startService(intent) }
        }

        fun prevChapter(context: Context) {
            if (_playbackState.value.active) sendAction(context, ACTION_PREV_CHAPTER)
        }

        fun nextChapter(context: Context) {
            if (_playbackState.value.active) sendAction(context, ACTION_NEXT_CHAPTER)
        }

        fun stop(context: Context) {
            if (_playbackState.value.active) sendAction(context, ACTION_STOP)
        }

        private fun sendAction(context: Context, action: String) {
            val intent = Intent(context, AudiobookPlaybackService::class.java).setAction(action)
            runCatching { context.startService(intent) }
        }
    }
}
