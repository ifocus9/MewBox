package com.mewbox.tv.reader.tts

import android.content.Context
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import timber.log.Timber
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton

/** 系统 TTS 引擎信息 */
data class SystemTtsEngineInfo(
    val packageName: String,
    val label: String,
)

/**
 * Android 原生系统 TTS 封装（离线兜底，兼支持 MultiTTS 等第三方系统语音引擎）：
 * - 使用单调递增 utteranceId + onStart 门闩，防止旧句迟到回调导致跳句/跳章
 */
@Singleton
class SystemTtsEngine @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    private val initMutex = Mutex()
    private var tts: TextToSpeech? = null
    private var currentEnginePkg: String = ""
    private val utteranceSeq = AtomicLong(0L)

    @Volatile private var activeUtteranceId: String = ""
    @Volatile private var startedUtteranceId: String = ""
    @Volatile private var onUtteranceDone: ((String) -> Unit)? = null
    @Volatile private var onUtteranceError: ((String, String) -> Unit)? = null

    suspend fun listEngines(): List<SystemTtsEngineInfo> = withContext(Dispatchers.IO) {
        val probe = ensureInitialized(currentEnginePkg).getOrNull() ?: return@withContext emptyList()
        runCatching {
            probe.engines.map { SystemTtsEngineInfo(packageName = it.name, label = it.label) }
        }.getOrDefault(emptyList())
    }

    suspend fun ensureInitialized(enginePkg: String = ""): Result<TextToSpeech> = initMutex.withLock {
        val normalized = enginePkg.trim()
        val existing = tts
        if (existing != null && normalized == currentEnginePkg) {
            return@withLock Result.success(existing)
        }
        releaseLocked()

        val deferred = CompletableDeferred<Int>()
        val created = withContext(Dispatchers.Main) {
            val listener = TextToSpeech.OnInitListener { status ->
                if (!deferred.isCompleted) deferred.complete(status)
            }
            if (normalized.isNotEmpty()) {
                TextToSpeech(context, listener, normalized)
            } else {
                TextToSpeech(context, listener)
            }
        }

        val status = runCatching {
            withTimeout(5_000L) { deferred.await() }
        }.getOrElse {
            withContext(Dispatchers.Main) { created.shutdown() }
            return@withLock Result.failure(IllegalStateException("系统语音引擎初始化超时"))
        }

        if (status != TextToSpeech.SUCCESS) {
            withContext(Dispatchers.Main) { created.shutdown() }
            return@withLock Result.failure(IllegalStateException("未检测到可用的系统 TTS 引擎"))
        }

        created.setLanguage(Locale.SIMPLIFIED_CHINESE)
        created.setOnUtteranceProgressListener(
            object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {
                    if (utteranceId != null && utteranceId == activeUtteranceId) {
                        startedUtteranceId = utteranceId
                    }
                }

                override fun onDone(utteranceId: String?) {
                    // 门闩校验：仅当与当前活跃句匹配且已收到 onStart 时才推进
                    if (utteranceId != null &&
                        utteranceId == activeUtteranceId &&
                        utteranceId == startedUtteranceId
                    ) {
                        onUtteranceDone?.invoke(utteranceId)
                    }
                }

                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) {
                    if (utteranceId != null && utteranceId == activeUtteranceId) {
                        onUtteranceError?.invoke(utteranceId, "系统 TTS 朗读失败")
                    }
                }

                override fun onError(utteranceId: String?, errorCode: Int) {
                    if (utteranceId != null && utteranceId == activeUtteranceId) {
                        onUtteranceError?.invoke(utteranceId, "系统 TTS 错误码：$errorCode")
                    }
                }
            },
        )
        tts = created
        currentEnginePkg = normalized
        Result.success(created)
    }

    suspend fun speak(
        text: String,
        rate: Float,
        enginePkg: String,
        onDone: (String) -> Unit,
        onError: (String) -> Unit,
    ): Result<String> {
        val instance = ensureInitialized(enginePkg).getOrElse { return Result.failure(it) }
        val uttId = "utt_${utteranceSeq.incrementAndGet()}"
        activeUtteranceId = uttId
        startedUtteranceId = ""
        onUtteranceDone = { id -> if (id == uttId) onDone(id) }
        onUtteranceError = { id, msg -> if (id == uttId) onError(msg) }

        return withContext(Dispatchers.Main) {
            instance.setSpeechRate(rate.coerceIn(0.5f, 2.5f))
            val code = instance.speak(text, TextToSpeech.QUEUE_FLUSH, null, uttId)
            if (code == TextToSpeech.SUCCESS) {
                Result.success(uttId)
            } else {
                Result.failure(IllegalStateException("系统 TTS 调用失败（引擎可能异常）"))
            }
        }
    }

    fun stop() {
        activeUtteranceId = ""
        startedUtteranceId = ""
        onUtteranceDone = null
        onUtteranceError = null
        runCatching { tts?.stop() }.onFailure { Timber.w(it, "停止系统 TTS 失败") }
    }

    private suspend fun releaseLocked() {
        val old = tts ?: return
        tts = null
        currentEnginePkg = ""
        stop()
        withContext(Dispatchers.Main) {
            runCatching { old.shutdown() }
        }
    }
}
