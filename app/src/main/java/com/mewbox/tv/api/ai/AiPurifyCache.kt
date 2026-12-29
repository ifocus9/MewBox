package com.mewbox.tv.api.ai

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import timber.log.Timber
import java.io.File
import java.security.MessageDigest
import javax.inject.Inject
import javax.inject.Singleton

/**
 * AI 净化结果两级缓存（内存 LRU + 磁盘 JSON 文件）。
 *
 * 缓存 Key 绑定净化类型、「保留资源大小」开关与模型指纹（协议 + 服务地址 + 模型 ID），
 * 切换模型或调整参数后自动隔离旧缓存；支持一键清空。
 */
@Singleton
class AiPurifyCache internal constructor(
    private val cacheFile: File,
) {
    @Inject
    constructor(@ApplicationContext context: Context) : this(
        File(context.cacheDir, CACHE_FILE_NAME),
    )

    private val lock = Any()
    private val json = Json { ignoreUnknownKeys = true }
    private var loaded = false

    private val memoryCache = object : LinkedHashMap<String, String>(256, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?): Boolean {
            return size > MAX_ENTRIES
        }
    }

    fun getEpisodeBatch(
        fingerprint: String,
        keepSize: Boolean,
        rawNames: List<String>,
    ): List<String>? {
        if (rawNames.isEmpty()) return emptyList()
        val key = episodeBatchKey(fingerprint, keepSize, rawNames)
        val rawJson = synchronized(lock) {
            ensureLoadedLocked()
            memoryCache[key]
        } ?: return null
        return runCatching {
            val array = json.parseToJsonElement(rawJson).jsonArray
            if (array.size != rawNames.size) return null
            array.map { it.jsonPrimitive.contentOrNull ?: return null }
        }.getOrNull()
    }

    fun putEpisodeBatch(
        fingerprint: String,
        keepSize: Boolean,
        rawNames: List<String>,
        purified: List<String>,
    ) {
        if (rawNames.isEmpty() || purified.size != rawNames.size) return
        val key = episodeBatchKey(fingerprint, keepSize, rawNames)
        val serialized = JsonArray(purified.map { JsonPrimitive(it) }).toString()
        synchronized(lock) {
            ensureLoadedLocked()
            memoryCache[key] = serialized
            persistLocked()
        }
    }

    fun getSearchTitle(fingerprint: String, rawTitle: String): String? {
        if (rawTitle.isBlank()) return rawTitle
        val key = searchTitleKey(fingerprint, rawTitle)
        return synchronized(lock) {
            ensureLoadedLocked()
            memoryCache[key]
        }
    }

    fun putSearchTitle(fingerprint: String, rawTitle: String, purified: String) {
        if (rawTitle.isBlank() || purified.isBlank()) return
        val key = searchTitleKey(fingerprint, rawTitle)
        synchronized(lock) {
            ensureLoadedLocked()
            memoryCache[key] = purified
            persistLocked()
        }
    }

    fun putSearchTitles(fingerprint: String, entries: Map<String, String>) {
        if (entries.isEmpty()) return
        synchronized(lock) {
            ensureLoadedLocked()
            var changed = false
            for ((raw, purified) in entries) {
                if (raw.isBlank() || purified.isBlank()) continue
                memoryCache[searchTitleKey(fingerprint, raw)] = purified
                changed = true
            }
            if (changed) {
                persistLocked()
            }
        }
    }

    fun entryCount(): Int = synchronized(lock) {
        ensureLoadedLocked()
        memoryCache.size
    }

    fun clear(): Int = synchronized(lock) {
        ensureLoadedLocked()
        val count = memoryCache.size
        memoryCache.clear()
        runCatching {
            if (cacheFile.exists()) cacheFile.delete()
            val tmpFile = File(cacheFile.parentFile, "${cacheFile.name}.tmp")
            if (tmpFile.exists()) tmpFile.delete()
        }.onFailure { err ->
            Timber.w(err, "清除 AI 净化缓存文件失败")
        }
        count
    }

    private fun ensureLoadedLocked() {
        if (loaded) return
        loaded = true
        if (!cacheFile.isFile) return
        runCatching {
            val content = cacheFile.readText(Charsets.UTF_8)
            if (content.isBlank()) return
            val obj = json.parseToJsonElement(content).jsonObject
            for ((k, v) in obj) {
                val text = v.jsonPrimitive.contentOrNull ?: continue
                memoryCache[k] = text
            }
        }.onFailure { err ->
            Timber.w(err, "读取 AI 净化缓存失败，将重置缓存")
        }
    }

    private fun persistLocked() {
        runCatching {
            cacheFile.parentFile?.let { parent ->
                if (!parent.exists()) parent.mkdirs()
            }
            val payload: JsonObject = buildJsonObject {
                for ((k, v) in memoryCache) {
                    put(k, JsonPrimitive(v))
                }
            }
            val tmpFile = File(cacheFile.parentFile, "${cacheFile.name}.tmp")
            tmpFile.writeText(payload.toString(), Charsets.UTF_8)
            if (!tmpFile.renameTo(cacheFile)) {
                cacheFile.writeText(payload.toString(), Charsets.UTF_8)
                tmpFile.delete()
            }
        }.onFailure { err ->
            Timber.w(err, "持久化 AI 净化缓存失败")
        }
    }

    companion object {
        private const val CACHE_FILE_NAME = "ai_purify_cache.json"
        private const val MAX_ENTRIES = 2000

        internal fun episodeBatchKey(
            fingerprint: String,
            keepSize: Boolean,
            rawNames: List<String>,
        ): String {
            val sizeFlag = if (keepSize) "1" else "0"
            return "ep|$sizeFlag|$fingerprint|${sha256(rawNames.joinToString("\u001F"))}"
        }

        internal fun searchTitleKey(fingerprint: String, rawTitle: String): String {
            return "st|$fingerprint|${sha256(rawTitle)}"
        }

        private fun sha256(input: String): String {
            val digest = MessageDigest.getInstance("SHA-256")
                .digest(input.toByteArray(Charsets.UTF_8))
            val out = StringBuilder(digest.size * 2)
            for (b in digest) {
                val v = b.toInt() and 0xFF
                out.append(HEX_CHARS[v ushr 4])
                out.append(HEX_CHARS[v and 0x0F])
            }
            return out.toString()
        }

        private val HEX_CHARS = "0123456789abcdef".toCharArray()
    }
}
