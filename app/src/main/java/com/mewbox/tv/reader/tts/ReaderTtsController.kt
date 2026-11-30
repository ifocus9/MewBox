package com.mewbox.tv.reader.tts

import android.content.Context
import android.media.AudioAttributes as AndroidAudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.os.SystemClock
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import com.mewbox.tv.api.config.ReaderSettingsRepository
import com.mewbox.tv.bean.BookEntity
import com.mewbox.tv.bean.ReaderSettings
import com.mewbox.tv.bean.TtsEngineType
import com.mewbox.tv.bean.TtsPlaybackStatus
import com.mewbox.tv.bean.TtsSentence
import com.mewbox.tv.bean.TtsUiState
import com.mewbox.tv.domain.book.BookRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import timber.log.Timber
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.max

/**
 * 听书状态机与统一调度中心（严格与影视 Players 隔离）：
 * - Edge / OpenAI 引擎：使用独立轻量 ExoPlayer 队列 + 并发预取后续 2 句，实现句间无缝衔接
 * - 系统 TTS 引擎：事件驱动推进 + onStart 门闩 + 超时看门狗防卡句
 * - 章末自动续章；支持音频焦点管理与退出自动保存停点
 */
@Singleton
class ReaderTtsController @Inject constructor(
    @ApplicationContext private val context: Context,
    private val bookRepository: BookRepository,
    private val readerSettings: ReaderSettingsRepository,
    private val edgeTtsEngine: EdgeTtsEngine,
    private val openAiTtsEngine: OpenAiTtsEngine,
    private val systemTtsEngine: SystemTtsEngine,
) {
    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private val audioManager = context.getSystemService(AudioManager::class.java)

    private val _state = MutableStateFlow(TtsUiState())
    val state: StateFlow<TtsUiState> = _state.asStateFlow()

    private var currentBook: BookEntity? = null
    private var sentences: List<TtsSentence> = emptyList()
    private var currentChapterIndex: Int = 0
    private var totalChapters: Int = 0
    private var currentSettings: ReaderSettings = ReaderSettings()

    /** 网络语音独立轻量 ExoPlayer（仅在需要时于主线程懒创建） */
    private var audioPlayer: ExoPlayer? = null
    private var queuedUpToIndex: Int = -1
    private val queuedIndices = HashSet<Int>()
    private val prefetchSemaphore = Semaphore(2)
    private var sessionJob: Job? = null
    private var watchdogJob: Job? = null
    private var sessionSerial: Long = 0L

    private var audioFocusRequest: AudioFocusRequest? = null
    private var pausedByFocusLoss = false
    private var accumulatedTtsMs: Long = 0L
    private var ttsPlayingSinceElapsedMs: Long? = null

    private val focusChangeListener = AudioManager.OnAudioFocusChangeListener { focusChange ->
        when (focusChange) {
            AudioManager.AUDIOFOCUS_LOSS,
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT,
            -> {
                if (_state.value.status == TtsPlaybackStatus.Playing) {
                    pausedByFocusLoss = focusChange == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT
                    pause()
                }
            }
            AudioManager.AUDIOFOCUS_GAIN -> {
                if (pausedByFocusLoss && _state.value.status == TtsPlaybackStatus.Paused) {
                    pausedByFocusLoss = false
                    resume()
                }
            }
        }
    }

    init {
        scope.launch {
            readerSettings.settingsFlow.collect { latest ->
                val engineChanged = currentSettings.ttsEngine != latest.ttsEngine
                val rateChanged = currentSettings.ttsRate != latest.ttsRate
                currentSettings = latest
                if (_state.value.isActive) {
                    _state.update { it.copy(rate = latest.ttsRate, engineType = latest.ttsEngine) }
                    if (rateChanged && latest.ttsEngine != TtsEngineType.System) {
                        audioPlayer?.playbackParameters = PlaybackParameters(1.0f)
                    }
                    if (engineChanged || rateChanged) {
                        val idx = _state.value.sentenceIndex.coerceAtLeast(0)
                        if (_state.value.status == TtsPlaybackStatus.Playing) {
                            restartFromSentence(idx)
                        }
                    }
                }
            }
        }
    }

    private fun ensureAudioPlayer(): ExoPlayer {
        audioPlayer?.let { return it }
        val attrs = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_SPEECH)
            .build()
        val player = ExoPlayer.Builder(context)
            .setAudioAttributes(attrs, false)
            .setHandleAudioBecomingNoisy(true)
            .build()
        player.addListener(
            object : Player.Listener {
                override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                    val idx = mediaItem?.mediaId?.toIntOrNull() ?: return
                    if (!_state.value.isActive) return
                    onSentencePlaying(idx)
                    prefetchAround(idx)
                }

                override fun onPlaybackStateChanged(playbackState: Int) {
                    if (playbackState == Player.STATE_ENDED && _state.value.isActive) {
                        val lastIdx = _state.value.sentenceIndex
                        if (lastIdx >= sentences.lastIndex) {
                            scope.launch { advanceToNextChapter() }
                        }
                    }
                }

                override fun onPlayerError(error: PlaybackException) {
                    Timber.w(error, "听书 ExoPlayer 播放出错")
                    _state.update {
                        it.copy(
                            status = TtsPlaybackStatus.Error,
                            errorMessage = "语音播放出错：${error.message ?: "未知异常"}",
                        )
                    }
                }
            },
        )
        audioPlayer = player
        return player
    }

    fun startBook(
        book: BookEntity,
        chapterIndex: Int,
        chapterTitle: String,
        paragraphs: List<String>,
        startSentenceIndex: Int = 0,
        startFromCharOffset: Int = 0,
    ) {
        scope.launch {
            currentSettings = readerSettings.settingsFlow.first()
            currentBook = book
            totalChapters = book.chapterCount.coerceAtLeast(1)
            val split = withContext(Dispatchers.Default) { SentenceSplitter.splitChapter(paragraphs) }
            if (split.isEmpty()) {
                _state.update {
                    TtsUiState(
                        status = TtsPlaybackStatus.Error,
                        bookId = book.id,
                        bookTitle = book.title,
                        chapterIndex = chapterIndex,
                        chapterTitle = chapterTitle,
                        engineType = currentSettings.ttsEngine,
                        errorMessage = "当前章节没有可朗读的正文内容",
                    )
                }
                return@launch
            }
            sentences = split
            currentChapterIndex = chapterIndex

            val resolvedIdx = when {
                startSentenceIndex > 0 -> startSentenceIndex.coerceIn(0, split.lastIndex)
                startFromCharOffset > 0 -> findSentenceIndexByCharOffset(paragraphs, split, startFromCharOffset)
                else -> 0
            }

            requestFocus()
            ReaderTtsService.ensureStarted(context)
            restartFromSentence(resolvedIdx, chapterTitleOverride = chapterTitle)
        }
    }

    fun togglePlayPause() {
        when (_state.value.status) {
            TtsPlaybackStatus.Playing, TtsPlaybackStatus.Loading -> pause()
            TtsPlaybackStatus.Paused, TtsPlaybackStatus.Error -> resume()
            TtsPlaybackStatus.Idle -> Unit
        }
    }

    fun pause() {
        pauseTtsTimer()
        pausedByFocusLoss = false
        sessionSerial++
        sessionJob?.cancel()
        watchdogJob?.cancel()
        audioPlayer?.pause()
        systemTtsEngine.stop()
        if (_state.value.isActive) {
            _state.update { it.copy(status = TtsPlaybackStatus.Paused) }
        }
    }

    fun resume() {
        if (!_state.value.isActive) return
        val idx = _state.value.sentenceIndex.coerceAtLeast(0)
        requestFocus()
        ReaderTtsService.ensureStarted(context)
        if (currentSettings.ttsEngine != TtsEngineType.System) {
            val player = audioPlayer
            if (player != null && player.mediaItemCount > 0 && player.playbackState != Player.STATE_IDLE &&
                _state.value.status == TtsPlaybackStatus.Paused
            ) {
                player.play()
                resumeTtsTimer()
                _state.update { it.copy(status = TtsPlaybackStatus.Playing, errorMessage = null) }
                return
            }
        }
        restartFromSentence(idx)
    }

    fun previousSentence() {
        if (!_state.value.isActive) return
        val target = _state.value.sentenceIndex - 1
        if (target >= 0) {
            restartFromSentence(target)
        } else {
            scope.launch { jumpChapter(currentChapterIndex - 1, fromEnd = true) }
        }
    }

    fun nextSentence() {
        if (!_state.value.isActive) return
        val target = _state.value.sentenceIndex + 1
        if (target <= sentences.lastIndex) {
            restartFromSentence(target)
        } else {
            scope.launch { advanceToNextChapter() }
        }
    }

    fun updateRate(rate: Float) {
        scope.launch {
            readerSettings.setTtsRate(rate)
        }
    }

    fun stop() {
        pauseTtsTimer()
        val finishedBookId = currentBook?.id
        val deltaSeconds = (accumulatedTtsMs / 1000L).coerceAtLeast(0L)
        accumulatedTtsMs = 0L

        sessionSerial++
        sessionJob?.cancel()
        watchdogJob?.cancel()
        audioPlayer?.stop()
        audioPlayer?.clearMediaItems()
        systemTtsEngine.stop()
        queuedIndices.clear()
        queuedUpToIndex = -1
        abandonFocus()
        currentBook = null
        sentences = emptyList()
        _state.value = TtsUiState()

        if (!finishedBookId.isNullOrBlank()) {
            scope.launch {
                bookRepository.finishReadingSession(finishedBookId, deltaSeconds)
            }
        }
    }

    /** 在阅读设置页试听当前配置的语音引擎与音色 */
    fun previewCurrentVoice(sampleText: String = "欢迎使用轻影听书，愿文字伴你度过安静时光。") {
        scope.launch {
            val settings = readerSettings.settingsFlow.first()
            currentSettings = settings
            stop()
            val previewSentence = TtsSentence(
                index = 0,
                paragraphIndex = 0,
                startInParagraph = 0,
                endInParagraph = sampleText.length,
                text = sampleText,
                isDialog = false,
            )
            sentences = listOf(previewSentence)
            currentBook = null
            _state.value = TtsUiState(
                status = TtsPlaybackStatus.Loading,
                bookId = "__preview__",
                bookTitle = "音色试听",
                chapterTitle = settings.ttsEngine.label,
                sentenceIndex = 0,
                currentSentence = previewSentence,
                totalSentences = 1,
                rate = settings.ttsRate,
                engineType = settings.ttsEngine,
            )
            requestFocus()
            if (settings.ttsEngine == TtsEngineType.System) {
                val res = systemTtsEngine.speak(
                    text = sampleText,
                    rate = settings.ttsRate,
                    enginePkg = settings.systemTtsEnginePkg,
                    onDone = { scope.launch { stop() } },
                    onError = { msg ->
                        scope.launch {
                            _state.update { it.copy(status = TtsPlaybackStatus.Error, errorMessage = msg) }
                        }
                    },
                )
                res.onSuccess {
                    _state.update { it.copy(status = TtsPlaybackStatus.Playing) }
                }.onFailure { err ->
                    _state.update {
                        it.copy(status = TtsPlaybackStatus.Error, errorMessage = err.message ?: "试听失败")
                    }
                }
            } else {
                val synthResult = synthesizeWithNetworkEngine(previewSentence, settings)
                synthResult.onSuccess { file ->
                    val player = ensureAudioPlayer()
                    player.stop()
                    player.clearMediaItems()
                    player.setMediaItem(
                        MediaItem.Builder().setUri(file.toURI().toString()).setMediaId("0").build(),
                    )
                    player.prepare()
                    player.play()
                    _state.update { it.copy(status = TtsPlaybackStatus.Playing) }
                }.onFailure { err ->
                    _state.update {
                        it.copy(status = TtsPlaybackStatus.Error, errorMessage = err.message ?: "试听合成失败")
                    }
                }
            }
        }
    }

    private fun restartFromSentence(index: Int, chapterTitleOverride: String? = null) {
        val list = sentences
        if (list.isEmpty()) return
        val safeIdx = index.coerceIn(0, list.lastIndex)
        val serial = ++sessionSerial
        sessionJob?.cancel()
        watchdogJob?.cancel()
        queuedIndices.clear()
        queuedUpToIndex = -1

        val book = currentBook
        val sentence = list[safeIdx]
        _state.update {
            TtsUiState(
                status = TtsPlaybackStatus.Loading,
                bookId = book?.id ?: "__preview__",
                bookTitle = book?.title ?: "音色试听",
                chapterIndex = currentChapterIndex,
                chapterTitle = chapterTitleOverride ?: it.chapterTitle,
                sentenceIndex = safeIdx,
                currentSentence = sentence,
                totalSentences = list.size,
                rate = currentSettings.ttsRate,
                engineType = currentSettings.ttsEngine,
            )
        }

        if (currentSettings.ttsEngine == TtsEngineType.System) {
            audioPlayer?.stop()
            audioPlayer?.clearMediaItems()
            speakWithSystemEngine(safeIdx, serial)
        } else {
            systemTtsEngine.stop()
            sessionJob = scope.launch {
                val synth = synthesizeWithNetworkEngine(sentence, currentSettings)
                if (serial != sessionSerial) return@launch
                synth.onSuccess { file ->
                    val player = ensureAudioPlayer()
                    player.stop()
                    player.clearMediaItems()
                    queuedIndices.add(safeIdx)
                    queuedUpToIndex = safeIdx
                    player.setMediaItem(
                        MediaItem.Builder()
                            .setUri(file.toURI().toString())
                            .setMediaId(safeIdx.toString())
                            .build(),
                    )
                    player.prepare()
                    player.play()
                    onSentencePlaying(safeIdx)
                    prefetchAround(safeIdx)
                }.onFailure { err ->
                    if (err is CancellationException) throw err
                    _state.update {
                        it.copy(
                            status = TtsPlaybackStatus.Error,
                            errorMessage = err.message ?: "语音合成失败，可切换至系统 TTS",
                        )
                    }
                }
            }
        }
    }

    private fun speakWithSystemEngine(index: Int, serial: Long) {
        val sentence = sentences.getOrNull(index) ?: return
        sessionJob = scope.launch {
            val res = systemTtsEngine.speak(
                text = sentence.text,
                rate = currentSettings.ttsRate,
                enginePkg = currentSettings.systemTtsEnginePkg,
                onDone = {
                    scope.launch {
                        if (serial == sessionSerial && _state.value.status == TtsPlaybackStatus.Playing) {
                            watchdogJob?.cancel()
                            val next = index + 1
                            if (next <= sentences.lastIndex) {
                                speakWithSystemEngine(next, serial)
                            } else {
                                advanceToNextChapter()
                            }
                        }
                    }
                },
                onError = { msg ->
                    scope.launch {
                        if (serial == sessionSerial) {
                            watchdogJob?.cancel()
                            _state.update { it.copy(status = TtsPlaybackStatus.Error, errorMessage = msg) }
                        }
                    }
                },
            )
            if (serial != sessionSerial) return@launch
            res.onSuccess {
                onSentencePlaying(index)
                startWatchdog(index, sentence.text, serial)
            }.onFailure { err ->
                _state.update {
                    it.copy(
                        status = TtsPlaybackStatus.Error,
                        errorMessage = err.message ?: "系统 TTS 不可用",
                    )
                }
            }
        }
    }

    private fun startWatchdog(index: Int, text: String, serial: Long) {
        watchdogJob?.cancel()
        val timeoutMs = max(15_000L, (text.length / currentSettings.ttsRate * 600f).toLong() + 10_000L)
        watchdogJob = scope.launch {
            delay(timeoutMs)
            if (serial == sessionSerial &&
                _state.value.status == TtsPlaybackStatus.Playing &&
                _state.value.sentenceIndex == index
            ) {
                Timber.w("系统 TTS 看门狗超时自动推进: index=%d", index)
                val next = index + 1
                if (next <= sentences.lastIndex) {
                    speakWithSystemEngine(next, serial)
                } else {
                    advanceToNextChapter()
                }
            }
        }
    }

    private fun prefetchAround(currentIndex: Int) {
        val serial = sessionSerial
        val settings = currentSettings
        if (settings.ttsEngine == TtsEngineType.System) return
        val maxEnd = (currentIndex + PREFETCH_LOOKAHEAD).coerceAtMost(sentences.lastIndex)
        if (maxEnd <= queuedUpToIndex) return

        val startTarget = (queuedUpToIndex + 1).coerceAtLeast(currentIndex + 1)
        queuedUpToIndex = maxEnd
        scope.launch {
            for (idx in startTarget..maxEnd) {
                if (serial != sessionSerial || idx in queuedIndices) continue
                val sentence = sentences.getOrNull(idx) ?: continue
                val file = prefetchSemaphore.withPermit {
                    if (serial != sessionSerial) return@withPermit null
                    synthesizeWithNetworkEngine(sentence, settings).getOrNull()
                } ?: continue
                if (serial != sessionSerial || idx in queuedIndices) continue
                queuedIndices.add(idx)
                audioPlayer?.addMediaItem(
                    MediaItem.Builder()
                        .setUri(file.toURI().toString())
                        .setMediaId(idx.toString())
                        .build(),
                )
            }
        }
    }

    private suspend fun synthesizeWithNetworkEngine(
        sentence: TtsSentence,
        settings: ReaderSettings,
    ): Result<File> {
        return when (settings.ttsEngine) {
            TtsEngineType.Edge -> edgeTtsEngine.synthesize(sentence, settings)
            TtsEngineType.OpenAi -> openAiTtsEngine.synthesize(sentence, settings)
            TtsEngineType.System -> Result.failure(IllegalStateException("当前为系统 TTS 模式"))
        }
    }

    private fun onSentencePlaying(index: Int) {
        val sentence = sentences.getOrNull(index) ?: return
        if (currentBook != null) {
            resumeTtsTimer()
        }
        _state.update {
            it.copy(
                status = TtsPlaybackStatus.Playing,
                sentenceIndex = index,
                currentSentence = sentence,
                totalSentences = sentences.size,
                errorMessage = null,
            )
        }
        val book = currentBook ?: return
        scope.launch {
            bookRepository.updateProgress(
                bookId = book.id,
                chapterIndex = currentChapterIndex,
                charOffset = book.lastCharOffset,
                ttsSentenceIndex = index,
                totalChapters = totalChapters,
            )
        }
    }

    private suspend fun advanceToNextChapter() {
        if (currentBook == null) {
            stop()
            return
        }
        jumpChapter(currentChapterIndex + 1, fromEnd = false)
    }

    private suspend fun jumpChapter(targetChapter: Int, fromEnd: Boolean) {
        val book = currentBook ?: return
        if (targetChapter < 0 || targetChapter >= totalChapters) {
            stop()
            return
        }
        val content = bookRepository.loadChapter(book, targetChapter)
        val split = withContext(Dispatchers.Default) { SentenceSplitter.splitChapter(content.paragraphs) }
        if (split.isEmpty()) {
            val nextTarget = if (fromEnd) targetChapter - 1 else targetChapter + 1
            if (nextTarget in 0 until totalChapters) {
                jumpChapter(nextTarget, fromEnd)
            } else {
                stop()
            }
            return
        }
        currentChapterIndex = targetChapter
        sentences = split
        val startIdx = if (fromEnd) split.lastIndex else 0
        restartFromSentence(startIdx, chapterTitleOverride = content.title)
    }

    private fun findSentenceIndexByCharOffset(
        paragraphs: List<String>,
        split: List<TtsSentence>,
        targetOffset: Int,
    ): Int {
        var acc = 0
        var targetParagraph = 0
        for (i in paragraphs.indices) {
            val nextAcc = acc + paragraphs[i].length + 1
            if (targetOffset < nextAcc) {
                targetParagraph = i
                break
            }
            acc = nextAcc
        }
        return split.indexOfFirst { it.paragraphIndex >= targetParagraph }.takeIf { it >= 0 } ?: 0
    }

    private fun requestFocus() {
        val am = audioManager ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(
                    AndroidAudioAttributes.Builder()
                        .setUsage(AndroidAudioAttributes.USAGE_MEDIA)
                        .setContentType(AndroidAudioAttributes.CONTENT_TYPE_SPEECH)
                        .build(),
                )
                .setOnAudioFocusChangeListener(focusChangeListener)
                .build()
            audioFocusRequest = req
            am.requestAudioFocus(req)
        } else {
            @Suppress("DEPRECATION")
            am.requestAudioFocus(
                focusChangeListener,
                AudioManager.STREAM_MUSIC,
                AudioManager.AUDIOFOCUS_GAIN,
            )
        }
    }

    private fun abandonFocus() {
        val am = audioManager ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            audioFocusRequest?.let { am.abandonAudioFocusRequest(it) }
            audioFocusRequest = null
        } else {
            @Suppress("DEPRECATION")
            am.abandonAudioFocus(focusChangeListener)
        }
    }

    private fun resumeTtsTimer() {
        if (ttsPlayingSinceElapsedMs == null) {
            ttsPlayingSinceElapsedMs = SystemClock.elapsedRealtime()
        }
    }

    private fun pauseTtsTimer() {
        val since = ttsPlayingSinceElapsedMs ?: return
        accumulatedTtsMs += (SystemClock.elapsedRealtime() - since).coerceAtLeast(0L)
        ttsPlayingSinceElapsedMs = null
    }

    companion object {
        private const val PREFETCH_LOOKAHEAD = 2
    }
}
