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
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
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
            "?TrustedClientToken=$TRUSTED_CLIENT_TOKEN" +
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
            .header("Cookie", "muid=${generateMuid()};")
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
        internal const val TRUSTED_CLIENT_TOKEN = "6A5AA1D4EAFF4E9FB37E23D68491D6F4"
        private const val CHROMIUM_FULL_VERSION = "143.0.3650.75"
        private const val CHROMIUM_MAJOR_VERSION = "143"
        private const val SEC_MS_GEC_VERSION = "2-$CHROMIUM_FULL_VERSION"
        private const val WIN_EPOCH_SECONDS = 11_644_473_600L
        private const val ORIGIN = "chrome-extension://jdiccldimpdaibmpdkjnbmckianbfold"
        private const val USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/$CHROMIUM_MAJOR_VERSION.0.0.0 Safari/537.36 Edg/$CHROMIUM_MAJOR_VERSION.0.0.0"
        private const val SYNTHESIS_TIMEOUT_MS = 15_000L
        private const val MAX_CACHE_BYTES = 50L * 1024L * 1024L

        private const val U32_MASK = 0xFFFF_FFFFL

        private val SHA256_INITIAL = longArrayOf(
            0x6A09E667L, 0xBB67AE85L, 0x3C6EF372L, 0xA54FF53AL,
            0x510E527FL, 0x9B05688CL, 0x1F83D9ABL, 0x5BE0CD19L,
        )
        private val SHA256_STATE = longArrayOf(
            0xFD9FBEA2L, 0x91243CE7L, 0xBE499094L, 0xCD2E1E0AL,
            0x6C006F49L, 0x04BD35ABL, 0xFEB0A7E4L, 0x03EFFBD2L,
        )
        private val SHA256_SCHEDULE = longArrayOf(
            0xEB24BF9EL, 0x1558691FL, 0xA0C09EE2L, 0x0CFA32BAL,
            0xA622EE8CL, 0xD1DD9491L, 0xC0DD25A0L, 0xF9E70AB6L,
            0xF0C31573L, 0x7058CE4EL, 0x7188E606L, 0x00E5AB33L,
            0xD258B060L, 0x72766564L,
        )
        private val SHA256_ROUND_CONSTANTS = longArrayOf(
            0x428A2F98L, 0x71374491L, 0xB5C0FBCFL, 0xE9B5DBA5L, 0x3956C25BL, 0x59F111F1L, 0x923F82A4L, 0xAB1C5ED5L,
            0xD807AA98L, 0x12835B01L, 0x243185BEL, 0x550C7DC3L, 0x72BE5D74L, 0x80DEB1FEL, 0x9BDC06A7L, 0xC19BF174L,
            0xE49B69C1L, 0xEFBE4786L, 0x0FC19DC6L, 0x240CA1CCL, 0x2DE92C6FL, 0x4A7484AAL, 0x5CB0A9DCL, 0x76F988DAL,
            0x983E5152L, 0xA831C66DL, 0xB00327C8L, 0xBF597FC7L, 0xC6E00BF3L, 0xD5A79147L, 0x06CA6351L, 0x14292967L,
            0x27B70A85L, 0x2E1B2138L, 0x4D2C6DFCL, 0x53380D13L, 0x650A7354L, 0x766A0ABBL, 0x81C2C92EL, 0x92722C85L,
            0xA2BFE8A1L, 0xA81A664BL, 0xC24B8B70L, 0xC76C51A3L, 0xD192E819L, 0xD6990624L, 0xF40E3585L, 0x106AA070L,
            0x19A4C116L, 0x1E376C08L, 0x2748774CL, 0x34B0BCB5L, 0x391C0CB3L, 0x4ED8AA4AL, 0x5B9CCA4FL, 0x682E6FF3L,
            0x748F82EEL, 0x78A5636FL, 0x84C87814L, 0x8CC70208L, 0x90BEFFFAL, 0xA4506CEBL, 0xBEF9A3F7L, 0xC67178F2L,
        )
        private const val SHA256_ADJUSTMENT = 0xC9DC06A7L
        private val SHA256_BLOCK_CONSTANTS = SHA256_ROUND_CONSTANTS.copyOf().apply { this[14] = SHA256_ADJUSTMENT }
        private const val SHA256_SIGMA0_ADJUSTMENT = 0x059C0B80L
        private const val SHA256_SIGMA1_ADJUSTMENT = 0x000B92C0L

        private val CS64_COEFFICIENTS = arrayOf(
            0xE82E91B1L to 0xB32700D0L, 0x44DE24C6L to 0x88DFF51DL,
            0x3BEB65BCL to 0x29514038L, 0xC89C5933L to 0xB328CBDFL,
            0x8D1EC211L to 0xD405B4D5L, 0x314EF5D5L to 0x26E55F3CL,
            0xE92491B1L to 0x607801C6L, 0xF0A5B9D5L to 0x82B2C1FBL,
            0x06064CF3L to 0xFA51A3DAL, 0xDA79FA60L to 0x207CC464L,
            0xBED20560L to 0x3C3C74F3L, 0x89F9C9F8L to 0xD2D14B61L,
            0x35FA38C6L to 0xBB04A2C1L, 0xCB49E3C6L to 0xC5626167L,
        )
        private const val CS64_FACTOR = 0x82893933L
        private const val CS64_ADJUSTMENT0 = 0xF2F90B1AL
        private const val CS64_ADJUSTMENT1 = 0x0B1A0000L

        private val secureRandom = SecureRandom()

        private fun rol16(value: Long): Long {
            val v = value and U32_MASK
            return ((v shl 16) or (v ushr 16)) and U32_MASK
        }

        private fun rotr32(value: Long, bits: Int): Long {
            val v = value and U32_MASK
            return ((v ushr bits) or (v shl (32 - bits))) and U32_MASK
        }

        private fun sigma0(value: Long): Long =
            (rotr32(value, 7) xor rotr32(value, 18) xor ((value and U32_MASK) ushr 3)) and U32_MASK

        private fun sigma1(value: Long): Long =
            (rotr32(value, 17) xor rotr32(value, 19) xor ((value and U32_MASK) ushr 10)) and U32_MASK

        private fun sha256Rounds(state: LongArray, words: LongArray, firstRound: Int = 0): LongArray {
            var a = state[0]
            var b = state[1]
            var c = state[2]
            var d = state[3]
            var e = state[4]
            var f = state[5]
            var g = state[6]
            var h = state[7]
            val constants = if (firstRound == 14) SHA256_BLOCK_CONSTANTS else SHA256_ROUND_CONSTANTS
            for (index in firstRound until 64) {
                val s1 = rotr32(e, 6) xor rotr32(e, 11) xor rotr32(e, 25)
                val ch = g xor (e and (f xor g))
                val t1 = (h + s1 + ch + constants[index] + words[index]) and U32_MASK
                val s0 = rotr32(a, 2) xor rotr32(a, 13) xor rotr32(a, 22)
                val maj = (a and b) or (c and (a or b))
                val t2 = (s0 + maj) and U32_MASK
                h = g
                g = f
                f = e
                e = (d + t1) and U32_MASK
                d = c
                c = b
                b = a
                a = (t1 + t2) and U32_MASK
            }
            return longArrayOf(a, b, c, d, e, f, g, h)
        }

        private fun expandSchedule(words: LongArray, firstWord: Int = 16) {
            for (index in firstWord until 64) {
                val s1 = sigma1(words[index - 2])
                val s0 = sigma0(words[index - 15])
                words[index] = (s1 + words[index - 7] + s0 + words[index - 16]) and U32_MASK
            }
        }

        private fun readBigEndianU32(bytes: ByteArray, offset: Int): Long {
            return ((bytes[offset].toLong() and 0xFFL) shl 24) or
                ((bytes[offset + 1].toLong() and 0xFFL) shl 16) or
                ((bytes[offset + 2].toLong() and 0xFFL) shl 8) or
                (bytes[offset + 3].toLong() and 0xFFL)
        }

        private fun readBigEndianU24(bytes: ByteArray, offset: Int): Long {
            return ((bytes[offset].toLong() and 0xFFL) shl 16) or
                ((bytes[offset + 1].toLong() and 0xFFL) shl 8) or
                (bytes[offset + 2].toLong() and 0xFFL)
        }

        private fun tokenSha256Init(head7: ByteArray): LongArray {
            val words = LongArray(64)
            words[14] = readBigEndianU24(head7, 0)
            words[15] = readBigEndianU32(head7, 3)
            for (index in 16 until 30) {
                var value = SHA256_SCHEDULE[index - 16]
                if (index - 2 >= 14) {
                    val s1 = sigma1(words[index - 2])
                    value += if (index == 16) (s1 xor SHA256_SIGMA1_ADJUSTMENT) else s1
                }
                if (index - 7 >= 14) {
                    value += words[index - 7]
                }
                if (index - 15 >= 14) {
                    val s0 = sigma0(words[index - 15])
                    value += if (index == 29) (s0 xor SHA256_SIGMA0_ADJUSTMENT) else s0
                }
                words[index] = value and U32_MASK
            }
            words[30] = (
                sigma1(words[28]) +
                    words[23] +
                    sigma0(words[15]) +
                    words[14] +
                    SHA256_ADJUSTMENT -
                    SHA256_ROUND_CONSTANTS[14]
                ) and U32_MASK
            expandSchedule(words, 31)
            val working = sha256Rounds(SHA256_STATE, words, 14)
            return LongArray(8) { idx -> (SHA256_INITIAL[idx] + working[idx]) and U32_MASK }
        }

        private fun tokenSha256Digest(data: ByteArray): ByteArray {
            require(data.size >= 7) { "Token data must be at least 7 bytes" }
            val totalLen = 57L + data.size
            val remLen = data.size - 7
            val padZeros = (55L - (totalLen % 64L)).mod(64L).toInt()
            val padded = ByteArray(remLen + 1 + padZeros + 8)
            System.arraycopy(data, 7, padded, 0, remLen)
            padded[remLen] = 0x80.toByte()
            val bitLen = totalLen * 8L
            val lenPos = padded.size - 8
            for (i in 0 until 8) {
                padded[lenPos + i] = ((bitLen ushr ((7 - i) * 8)) and 0xFFL).toByte()
            }

            val state = tokenSha256Init(data.copyOfRange(0, 7))
            val words = LongArray(64)
            var offset = 0
            while (offset < padded.size) {
                for (i in 0 until 16) {
                    words[i] = readBigEndianU32(padded, offset + i * 4)
                }
                expandSchedule(words, 16)
                val working = sha256Rounds(state, words, 0)
                for (i in 0 until 8) {
                    state[i] = (state[i] + working[i]) and U32_MASK
                }
                offset += 64
            }
            val out = ByteArray(32)
            for (i in 0 until 8) {
                val w = state[i]
                out[i * 4] = ((w ushr 24) and 0xFFL).toByte()
                out[i * 4 + 1] = ((w ushr 16) and 0xFFL).toByte()
                out[i * 4 + 2] = ((w ushr 8) and 0xFFL).toByte()
                out[i * 4 + 3] = (w and 0xFFL).toByte()
            }
            return out
        }

        private fun wordsLe4Even(data: ByteArray): LongArray {
            val pad = (-data.size).mod(4)
            val padded = if (pad == 0) data else data + ByteArray(pad)
            if (padded.isEmpty()) return LongArray(0)
            var count = padded.size / 4
            if (count % 2 != 0) count++
            val words = LongArray(count)
            val buf = ByteBuffer.wrap(padded).order(ByteOrder.LITTLE_ENDIAN)
            for (i in 0 until padded.size / 4) {
                words[i] = buf.int.toLong() and U32_MASK
            }
            return words
        }

        private fun cs64Digest(data: ByteArray, digest: ByteArray): Pair<Long, Long> {
            val buf = ByteBuffer.wrap(digest).order(ByteOrder.LITTLE_ENDIAN)
            val keyA = (buf.int.toLong() and U32_MASK) or 1L
            val keyB = (buf.int.toLong() and U32_MASK) or 1L
            val factorA = (keyA * CS64_FACTOR) and U32_MASK
            val factorB = (keyB * CS64_FACTOR) and U32_MASK

            val dataWithZero = ByteArray(data.size + 1)
            System.arraycopy(data, 0, dataWithZero, 1, data.size)
            val leWords = wordsLe4Even(dataWithZero)

            val totalPairs = CS64_COEFFICIENTS.size + leWords.size
            val terms = LongArray(totalPairs)
            val offsets = LongArray(totalPairs)
            for (i in CS64_COEFFICIENTS.indices) {
                val (coeff, off) = CS64_COEFFICIENTS[i]
                terms[i] = (coeff * (if (i % 2 == 0) factorA else factorB)) and U32_MASK
                offsets[i] = off
            }
            for (i in leWords.indices) {
                val word = leWords[i]
                var term = word * (if (i % 2 == 0) keyA else keyB)
                var off = rol16(word) * (if (i % 2 == 0) 0xEF0569FBL else 0xC31713DBL)
                if (i == 0) {
                    term += CS64_ADJUSTMENT0 * factorA
                    off += CS64_ADJUSTMENT1
                }
                val dst = CS64_COEFFICIENTS.size + i
                terms[dst] = term and U32_MASK
                offsets[dst] = off and U32_MASK
            }

            var swapAcc = 0L
            var swapLast = 0L
            var state = 0L
            var acc = 0L
            var index = 0
            while (index < terms.size) {
                val x = terms[index]
                val y = terms[index + 1]
                var t = rol16((offsets[index] + x) and U32_MASK)
                var q = (t * 0x76F50F34L) and U32_MASK
                swapAcc = (swapAcc + ((rol16(q) * 0xC3EFEA97L + q) and U32_MASK)) and U32_MASK

                t = rol16((offsets[index + 1] + y) and U32_MASK)
                q = (t * 0x1881CE3CL) and U32_MASK
                swapLast = (rol16(q) * 0x35BD1EC9L + q) and U32_MASK
                swapAcc = (swapAcc + swapLast) and U32_MASK

                state = (state * keyA + x) and U32_MASK
                state = (rol16(state) * 0xCF98B111L) and U32_MASK
                state = (rol16(state) * 0x87085B9FL) and U32_MASK
                state = (rol16(state) * 0x12CEB96DL) and U32_MASK
                state = (rol16(state) * 0x257E1D83L) and U32_MASK
                acc = (acc + state) and U32_MASK

                t = (state * keyB + y) and U32_MASK
                t = (rol16(t) * 0xA27416F5L) and U32_MASK
                t = (rol16(t) * 0xD38396FFL) and U32_MASK
                state = (rol16((rol16(t) * 0x7C932B89L) and U32_MASK) * 0xBFA49F69L) and U32_MASK
                acc = (acc + state) and U32_MASK
                index += 2
            }
            return (swapLast xor state) to (swapAcc xor acc)
        }

        internal fun generateSecMsGecV2(epochMillis: Long): String {
            val unixSeconds = epochMillis / 1000L
            val ticksSeconds = unixSeconds + WIN_EPOCH_SECONDS
            val roundedSeconds = ticksSeconds - (ticksSeconds % 300L)
            val winTicks = roundedSeconds * 10_000_000L
            val data = "$winTicks$TRUSTED_CLIENT_TOKEN".toByteArray(StandardCharsets.US_ASCII)
            val digest = tokenSha256Digest(data)
            val (csA, csB) = cs64Digest(data, digest)
            val csBytes = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
                .putInt(csA.toInt())
                .putInt(csB.toInt())
                .array()
            val csHex = csBytes.joinToString("") { "%02X".format(it) }
            val shaHex = digest.joinToString("") { "%02X".format(it) }
            return "$csHex-$shaHex"
        }

        private fun generateMuid(): String {
            val bytes = ByteArray(16)
            secureRandom.nextBytes(bytes)
            return bytes.joinToString("") { "%02X".format(it) }
        }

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

        internal fun sha256Hex(input: String): String {
            val digest = MessageDigest.getInstance("SHA-256")
                .digest(input.toByteArray(StandardCharsets.UTF_8))
            return digest.joinToString("") { "%02x".format(it) }
        }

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
