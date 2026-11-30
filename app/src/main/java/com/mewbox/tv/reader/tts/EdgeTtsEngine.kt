package com.mewbox.tv.reader.tts

import android.content.Context
import com.mewbox.tv.bean.ReaderSettings
import com.mewbox.tv.bean.TtsSentence
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import timber.log.Timber
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.charset.StandardCharsets
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.roundToInt

/**
 * 微软 Edge 神经语音直连合成引擎（纯 Kotlin + OkHttp WebSocket，零第三方依赖）：
 * - 对齐最新 Sec-MS-GEC v2 令牌算法（CS64 + 加盐 SHA-256 + MUID Cookie + 时钟偏差自动校准）
 * - 支持旁白 / 对话双音色与语速调控
 * - 本地缓存至 cacheDir/tts_audio/，避免重复合成
 */
@Singleton
class EdgeTtsEngine @Inject constructor(
    @ApplicationContext private val context: Context,
) : AudioSynthesizingTtsEngine {

    private val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .writeTimeout(10, TimeUnit.SECONDS)
            .build()
    }

    @Volatile
    private var clockSkewMillis: Long = 0L

    internal val cacheDir: File
        get() = File(context.cacheDir, "tts_audio").apply { if (!exists()) mkdirs() }

    override suspend fun synthesize(
        sentence: TtsSentence,
        settings: ReaderSettings,
    ): Result<File> = withContext(Dispatchers.IO) {
        val voice = if (settings.edgeDialogVoiceEnabled && sentence.isDialog) {
            settings.edgeDialogVoice
        } else {
            settings.edgeNarratorVoice
        }
        val ratePercent = rateToPercentString(settings.ttsRate)
        val cacheKey = sha256Hex("edge|$voice|$ratePercent|${sentence.text}")
        val outFile = File(cacheDir, "$cacheKey.mp3")
        if (outFile.exists() && outFile.length() > 128L) {
            outFile.setLastModified(System.currentTimeMillis())
            return@withContext Result.success(outFile)
        }

        val result = runCatching {
            val audioBytes = withTimeout(SYNTHESIS_TIMEOUT_MS) {
                try {
                    requestAudioBytes(sentence.text, voice, ratePercent)
                } catch (e: ClockSkewRetryException) {
                    Timber.i("校准微软服务器时钟偏差 %d ms 后重试 Edge-TTS", clockSkewMillis)
                    requestAudioBytes(sentence.text, voice, ratePercent)
                }
            }
            if (audioBytes.isEmpty()) {
                throw IllegalStateException("Edge 语音未返回有效音频数据")
            }
            val tmpFile = File(cacheDir, "$cacheKey.tmp")
            tmpFile.writeBytes(audioBytes)
            if (outFile.exists()) outFile.delete()
            if (!tmpFile.renameTo(outFile)) {
                outFile.writeBytes(audioBytes)
                tmpFile.delete()
            }
            trimCacheIfNeeded(cacheDir)
            outFile
        }
        result.onFailure { Timber.w(it, "Edge TTS 合成失败: voice=%s", voice) }
        result
    }

    private class ClockSkewRetryException : Exception()

    private suspend fun requestAudioBytes(
        text: String,
        voice: String,
        ratePercent: String,
    ): ByteArray {
        val connectionId = randomHexUuid()
        val requestId = randomHexUuid()
        val gec = generateSecMsGecV2(System.currentTimeMillis() + clockSkewMillis)
        val wsUrl = "wss://speech.platform.bing.com/consumer/speech/synthesize/readaloud/edge/v1" +
            "?TrustedClientToken=${EdgeTtsSecurity.TRUSTED_CLIENT_TOKEN}" +
            "&ConnectionId=$connectionId" +
            "&Sec-MS-GEC=$gec" +
            "&Sec-MS-GEC-Version=$SEC_MS_GEC_VERSION"

        val request = Request.Builder()
            .url(wsUrl)
            .header("Pragma", "no-cache")
            .header("Cache-Control", "no-cache")
            .header("Origin", ORIGIN)
            .header("User-Agent", USER_AGENT)
            .header("Accept-Encoding", "gzip, deflate, br")
            .header("Accept-Language", "en-US,en;q=0.9")
            .header("Cookie", "muid=${EdgeTtsSecurity.generateMuid()};")
            .build()

        val deferred = CompletableDeferred<ByteArray>()
        val audioBuffer = ByteArrayOutputStream(32 * 1024)

        val ws = client.newWebSocket(
            request,
            object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    val timestamp = currentEdgeTimestamp(System.currentTimeMillis() + clockSkewMillis)
                    val configMsg = buildString {
                        append("X-Timestamp:").append(timestamp).append("\r\n")
                        append("Content-Type:application/json; charset=utf-8\r\n")
                        append("Path:speech.config\r\n\r\n")
                        append(
                            """{"context":{"synthesis":{"audio":{"metadataoptions":{"sentenceBoundaryEnabled":"false","wordBoundaryEnabled":"false"},"outputFormat":"audio-24khz-48kbitrate-mono-mp3"}}}}""",
                        )
                    }
                    val ssml = buildSsml(text, voice, ratePercent)
                    val ssmlMsg = buildString {
                        append("X-RequestId:").append(requestId).append("\r\n")
                        append("Content-Type:application/ssml+xml\r\n")
                        append("X-Timestamp:").append(timestamp).append("Z\r\n")
                        append("Path:ssml\r\n\r\n")
                        append(ssml)
                    }
                    webSocket.send(configMsg)
                    webSocket.send(ssmlMsg)
                }

                override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                    val data = bytes.toByteArray()
                    if (data.size < 2) return
                    val headerLen = ((data[0].toInt() and 0xFF) shl 8) or (data[1].toInt() and 0xFF)
                    val headerEnd = 2 + headerLen
                    if (headerEnd > data.size) return
                    val header = String(data, 2, headerLen, StandardCharsets.UTF_8)
                    if (header.contains("Path:audio", ignoreCase = true)) {
                        audioBuffer.write(data, headerEnd, data.size - headerEnd)
                    }
                }

                override fun onMessage(webSocket: WebSocket, textMsg: String) {
                    if (textMsg.contains("Path:turn.end", ignoreCase = true)) {
                        if (!deferred.isCompleted) {
                            deferred.complete(audioBuffer.toByteArray())
                        }
                        webSocket.close(1000, "done")
                    }
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    if (deferred.isCompleted) return
                    if (response?.code == 403 && adjustClockSkewFromDateHeader(response.header("Date"))) {
                        deferred.completeExceptionally(ClockSkewRetryException())
                        return
                    }
                    val codeHint = response?.code?.let { " (HTTP $it)" } ?: ""
                    deferred.completeExceptionally(
                        IllegalStateException("Edge 语音连接失败$codeHint：${t.message ?: "网络异常"}", t),
                    )
                }

                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                    if (!deferred.isCompleted) {
                        val bytes = audioBuffer.toByteArray()
                        if (bytes.isNotEmpty()) {
                            deferred.complete(bytes)
                        } else {
                            deferred.completeExceptionally(
                                IllegalStateException("Edge 语音连接意外关闭 ($code $reason)"),
                            )
                        }
                    }
                }
            },
        )

        return try {
            deferred.await()
        } catch (t: Throwable) {
            ws.cancel()
            throw t
        }
    }

    private fun adjustClockSkewFromDateHeader(dateHeader: String?): Boolean {
        if (dateHeader.isNullOrBlank()) return false
        val fmt = SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss z", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }
        val serverMillis = runCatching { fmt.parse(dateHeader)?.time }.getOrNull() ?: return false
        val newSkew = serverMillis - System.currentTimeMillis()
        if (kotlin.math.abs(newSkew - clockSkewMillis) < 5_000L) return false
        clockSkewMillis = newSkew
        return true
    }

    companion object {
        private const val CHROMIUM_FULL_VERSION = "143.0.3650.75"
        private const val CHROMIUM_MAJOR_VERSION = "143"
        private const val SEC_MS_GEC_VERSION = "2-$CHROMIUM_FULL_VERSION"
        private const val ORIGIN = "chrome-extension://jdiccldimpdaibmpdkjnbmckianbfold"
        private const val USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/$CHROMIUM_MAJOR_VERSION.0.0.0 Safari/537.36 Edg/$CHROMIUM_MAJOR_VERSION.0.0.0"
        private const val SYNTHESIS_TIMEOUT_MS = 15_000L
        private const val MAX_CACHE_BYTES = 50L * 1024L * 1024L

        internal fun generateSecMsGecV2(epochMillis: Long): String =
            EdgeTtsSecurity.generateSecMsGecV2(epochMillis)

        internal fun rateToPercentString(rate: Float): String {
            val pct = ((rate - 1.0f) * 100f).roundToInt().coerceIn(-50, 200)
            return if (pct >= 0) "+$pct%" else "$pct%"
        }

        internal fun escapeXml(text: String): String = buildString(text.length) {
            for (ch in text) {
                when (ch) {
                    '&' -> append("&amp;")
                    '<' -> append("&lt;")
                    '>' -> append("&gt;")
                    '"' -> append("&quot;")
                    '\'' -> append("&apos;")
                    else -> append(ch)
                }
            }
        }

        internal fun buildSsml(text: String, voice: String, ratePercent: String): String {
            val escaped = escapeXml(text)
            return "<speak version='1.0' xmlns='http://www.w3.org/2001/10/synthesis' xml:lang='zh-CN'>" +
                "<voice name='$voice'>" +
                "<prosody pitch='+0Hz' rate='$ratePercent' volume='+0%'>$escaped</prosody>" +
                "</voice></speak>"
        }

        private fun currentEdgeTimestamp(epochMillis: Long): String {
            val fmt = SimpleDateFormat("EEE MMM dd yyyy HH:mm:ss 'GMT+0000 (Coordinated Universal Time)'", Locale.US)
            fmt.timeZone = TimeZone.getTimeZone("UTC")
            return fmt.format(Date(epochMillis))
        }

        private fun randomHexUuid(): String = UUID.randomUUID().toString().replace("-", "")

        internal fun sha256Hex(input: String): String = EdgeTtsSecurity.sha256Hex(input)

        internal fun trimCacheIfNeeded(dir: File) {
            val files = dir.listFiles()?.filter { it.isFile } ?: return
            var total = files.sumOf { it.length() }
            if (total <= MAX_CACHE_BYTES) return
            val sorted = files.sortedBy { it.lastModified() }
            for (file in sorted) {
                if (total <= MAX_CACHE_BYTES * 0.75) break
                val size = file.length()
                if (file.delete()) total -= size
            }
        }
    }
}
