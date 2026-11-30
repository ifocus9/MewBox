package com.mewbox.tv.api.net

import android.content.Context
import com.mewbox.tv.api.parser.optLong
import com.mewbox.tv.api.parser.optString
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import timber.log.Timber
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * 网盘检测结果的内存与 SharedPreferences 持久化缓存。
 */
internal class DriveCheckCache(
    private val context: Context,
) {
    private val memory = ConcurrentHashMap<String, DriveCheckService.DriveCheckResult>()

    init {
        load()
    }

    fun get(key: String): DriveCheckService.DriveCheckResult? {
        val result = memory[key] ?: return null
        if (System.currentTimeMillis() <= result.expiresAt) return result
        memory.remove(key)
        return null
    }

    fun put(key: String, result: DriveCheckService.DriveCheckResult) {
        memory[key] = result
        save()
    }

    fun makeResult(
        diskType: String,
        url: String,
        normalized: String,
        state: String,
        cacheHit: Boolean,
        summary: String,
    ): DriveCheckService.DriveCheckResult {
        val now = System.currentTimeMillis()
        return DriveCheckService.DriveCheckResult(
            type = diskType,
            url = url,
            normalizedUrl = normalized,
            state = state,
            cacheHit = cacheHit,
            checkedAt = now,
            expiresAt = now + ttl(state),
            summary = summary,
        )
    }

    private fun ttl(state: String): Long = when (state) {
        DriveCheckService.STATE_OK -> TimeUnit.HOURS.toMillis(1)
        DriveCheckService.STATE_UNSUPPORTED -> TimeUnit.HOURS.toMillis(24)
        DriveCheckService.STATE_BAD -> TimeUnit.HOURS.toMillis(6)
        DriveCheckService.STATE_LOCKED -> TimeUnit.HOURS.toMillis(12)
        else -> TimeUnit.MINUTES.toMillis(30)
    }

    private fun load() {
        runCatching {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val raw = prefs.getString(CACHE_KEY, null) ?: return
            val obj = DriveCheckUtils.parseObj(raw)
            val now = System.currentTimeMillis()
            for ((key, value) in obj) {
                val item = value as? JsonObject ?: continue
                val expiresAt = item.optLong("expiresAt", 0L)
                if (expiresAt > now) {
                    memory[key] = DriveCheckService.DriveCheckResult(
                        type = item.optString("type", ""),
                        url = item.optString("url", ""),
                        normalizedUrl = item.optString("normalizedUrl", ""),
                        state = item.optString("state", DriveCheckService.STATE_UNCERTAIN),
                        cacheHit = true,
                        checkedAt = item.optLong("checkedAt", now),
                        expiresAt = expiresAt,
                        summary = item.optString("summary", ""),
                    )
                }
            }
        }
    }

    @Synchronized
    private fun save() {
        runCatching {
            val now = System.currentTimeMillis()
            val sorted = memory.entries
                .filter { it.value.expiresAt > now }
                .sortedByDescending { it.value.checkedAt }
                .take(CACHE_LIMIT)
            val serialized = buildJsonObject {
                sorted.forEach { (k, v) -> put(k, v.toJson()) }
            }.toString()
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putString(CACHE_KEY, serialized)
                .apply()
        }.onFailure {
            Timber.w(it, "保存网盘检测缓存失败")
        }
    }

    companion object {
        private const val PREFS_NAME = "fongmi_drive_check"
        private const val CACHE_KEY = "drive_check_cache"
        private const val CACHE_LIMIT = 300
    }
}
