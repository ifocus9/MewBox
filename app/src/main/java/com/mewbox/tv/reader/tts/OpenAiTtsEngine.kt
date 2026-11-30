package com.mewbox.tv.reader.tts

import android.content.Context
import com.mewbox.tv.bean.OpenAiTtsConfig
import com.mewbox.tv.bean.ReaderSettings
import com.mewbox.tv.bean.TtsSentence
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import timber.log.Timber
import java.io.File
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * OpenAI /v1/audio/speech 兼容 HTTP TTS 引擎：
 * 支持接入字节豆包 / MiniMax / 硅基流动 / 自建 CosyVoice / Fish Speech 等高质量语音服务。
 */
@Singleton
class OpenAiTtsEngine @Inject constructor(
    @ApplicationContext private val context: Context,
) : AudioSynthesizingTtsEngine {

    private val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(25, TimeUnit.SECONDS)
            .writeTimeout(12, TimeUnit.SECONDS)
            .build()
    }

    private val json = Json { ignoreUnknownKeys = true }

    private val cacheDir: File
        get() = File(context.cacheDir, "tts_audio").apply { if (!exists()) mkdirs() }

    @Serializable
    private data class SpeechPayload(
        val model: String,
        val input: String,
        val voice: String,
        val speed: Float,
        val response_format: String = "mp3",
    )

    override suspend fun synthesize(
        sentence: TtsSentence,
        settings: ReaderSettings,
    ): Result<File> = withContext(Dispatchers.IO) {
        val cfg = settings.openAiConfig
        if (!cfg.isConfigured) {
            return@withContext Result.failure(IllegalStateException("请先在设置中填写自定义 HTTP 语音接口地址与音色"))
        }

        val endpoint = resolveEndpoint(cfg)
        val cacheKey = EdgeTtsEngine.sha256Hex("openai|$endpoint|${cfg.model}|${cfg.voice}|${settings.ttsRate}|${sentence.text}")
        val outFile = File(cacheDir, "$cacheKey.mp3")
        if (outFile.exists() && outFile.length() > 128L) {
            outFile.setLastModified(System.currentTimeMillis())
            return@withContext Result.success(outFile)
        }

        val result = runCatching {
            val bodyJson = json.encodeToString(
                SpeechPayload(
                    model = cfg.model.ifBlank { "tts-1" },
                    input = sentence.text,
                    voice = cfg.voice,
                    speed = settings.ttsRate.coerceIn(0.25f, 4.0f),
                ),
            )
            val reqBuilder = Request.Builder()
                .url(endpoint)
                .post(bodyJson.toRequestBody("application/json; charset=utf-8".toMediaType()))
            if (cfg.apiKey.isNotBlank()) {
                reqBuilder.header("Authorization", "Bearer ${cfg.apiKey}")
            }

            client.newCall(reqBuilder.build()).execute().use { resp ->
                if (!resp.isSuccessful) {
                    val errText = resp.body?.string()?.take(120).orEmpty()
                    throw IllegalStateException("语音接口 HTTP ${resp.code}${if (errText.isNotBlank()) ": $errText" else ""}")
                }
                val bytes = resp.body?.bytes() ?: ByteArray(0)
                if (bytes.size <= 64) {
                    throw IllegalStateException("语音接口未返回有效音频流")
                }
                val tmp = File(cacheDir, "$cacheKey.tmp")
                tmp.writeBytes(bytes)
                if (outFile.exists()) outFile.delete()
                if (!tmp.renameTo(outFile)) {
                    outFile.writeBytes(bytes)
                    tmp.delete()
                }
                EdgeTtsEngine.trimCacheIfNeeded(cacheDir)
                outFile
            }
        }
        result.onFailure { Timber.w(it, "自定义 HTTP TTS 合成失败: endpoint=%s", endpoint) }
        result
    }

    companion object {
        internal fun resolveEndpoint(cfg: OpenAiTtsConfig): String {
            val base = cfg.baseUrl.trim().trimEnd('/')
            return when {
                base.endsWith("/audio/speech") -> base
                base.endsWith("/v1") -> "$base/audio/speech"
                else -> "$base/v1/audio/speech"
            }
        }
    }
}
