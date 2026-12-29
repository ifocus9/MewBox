package com.mewbox.tv.api.tmdb

import android.content.Context
import androidx.collection.LruCache
import com.mewbox.tv.api.tmdb.bean.TmdbDetail
import com.mewbox.tv.api.tmdb.bean.TmdbSeasonDetail
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.serialization.json.Json
import timber.log.Timber
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/** 缓存命中的 TMDB 匹配记录（含可选的手动季覆盖）。 */
data class TmdbCachedMatch(
    val detail: TmdbDetail,
    val overrideSeason: Int? = null,
)

/**
 * TMDB 两级缓存：
 * 1. 内存 LruCache — 最近 50 条详情，进程存活期间有效
 * 2. 磁盘负缓存 — 仅持久化「接口成功返回零候选」的记录，7 天过期，避免冷门片反复触发无效网络请求
 * 3. 磁盘手动修正缓存 — 持久化用户手动指定的 TMDB 匹配结果，永久生效
 *
 * 注意：超时 / 网络错误 / 严格匹配未命中但仍有候选，都不写负缓存。
 */
@Singleton
class TmdbCache @Inject constructor(
    @param:ApplicationContext private val context: Context,
) {
    companion object {
        private val NEGATIVE_TTL_MS = TimeUnit.DAYS.toMillis(7)
        private const val PREF_NAME = "tmdb_negative_cache"
        private const val PREF_MANUAL_NAME = "tmdb_manual_overrides"
        // v2：旧版把「严格匹配未命中」也写进负缓存，导致译名差异片被误判 7 天不换海报。
        // 换前缀让所有 v1 条目一次性失效，无须清 App 数据。
        private const val KEY_NEG_PREFIX = "tmdb_neg_v2_"
        private const val KEY_SEASON_OVERRIDE_PREFIX = "season_override_"
    }

    private val json = Json {
        ignoreUnknownKeys = true
        coerceInputValues = true
        isLenient = true
    }

    private val detailCache = LruCache<String, TmdbDetail>(50)
    private val seasonOverrideCache = LruCache<String, Int>(50)
    private val seasonCache = LruCache<String, TmdbSeasonDetail>(80)
    private val prefs by lazy { context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE) }
    private val manualPrefs by lazy { context.getSharedPreferences(PREF_MANUAL_NAME, Context.MODE_PRIVATE) }

    fun putDetail(mediaType: String, tmdbId: Int, detail: TmdbDetail) {
        detailCache.put("${mediaType}_$tmdbId", detail)
    }

    fun getDetail(mediaType: String, tmdbId: Int): TmdbDetail? {
        return detailCache.get("${mediaType}_$tmdbId")
    }

    fun putSeason(tvId: Int, seasonNumber: Int, season: TmdbSeasonDetail) {
        seasonCache.put("${tvId}_s$seasonNumber", season)
    }

    fun getSeason(tvId: Int, seasonNumber: Int): TmdbSeasonDetail? {
        return seasonCache.get("${tvId}_s$seasonNumber")
    }

    fun putDetailByTitle(cleanedTitle: String, detail: TmdbDetail) {
        detailCache.put("title_$cleanedTitle", detail)
    }

    fun hasManualOverride(cleanedTitle: String): Boolean = manualPrefs.contains(cleanedTitle)

    /**
     * 保存用户手动修正的 TMDB 匹配结果（同时写入内存与磁盘持久化）
     */
    fun putManualOverride(
        cleanedTitle: String,
        detail: TmdbDetail,
        overrideSeason: Int? = null,
    ) {
        removeNegative(cleanedTitle)
        putDetailByTitle(cleanedTitle, detail)
        putDetail(detail.mediaType, detail.id, detail)
        val seasonKey = seasonOverrideKey(cleanedTitle)
        if (overrideSeason != null) {
            seasonOverrideCache.put(cleanedTitle, overrideSeason)
        } else {
            seasonOverrideCache.remove(cleanedTitle)
        }
        try {
            manualPrefs.edit().apply {
                putString(cleanedTitle, json.encodeToString(TmdbDetail.serializer(), detail))
                if (overrideSeason != null) {
                    putInt(seasonKey, overrideSeason)
                } else {
                    remove(seasonKey)
                }
            }.apply()
        } catch (e: Exception) {
            Timber.w(e, "保存 TMDB 手动修正缓存失败: $cleanedTitle")
        }
    }

    fun getMatchByTitle(cleanedTitle: String): TmdbCachedMatch? {
        val seasonKey = seasonOverrideKey(cleanedTitle)
        val memory = detailCache.get("title_$cleanedTitle")
        if (memory != null) {
            val overrideSeason = seasonOverrideCache.get(cleanedTitle)
                ?: if (manualPrefs.contains(seasonKey)) {
                    manualPrefs.getInt(seasonKey, -1).takeIf { it >= 0 }
                        ?.also { seasonOverrideCache.put(cleanedTitle, it) }
                } else {
                    null
                }
            return TmdbCachedMatch(memory, overrideSeason)
        }

        // 尝试从持久化手动修正中加载
        val savedJson = manualPrefs.getString(cleanedTitle, null)
        if (!savedJson.isNullOrBlank()) {
            try {
                val detail = json.decodeFromString<TmdbDetail>(savedJson)
                val overrideSeason = if (manualPrefs.contains(seasonKey)) {
                    manualPrefs.getInt(seasonKey, -1).takeIf { it >= 0 }
                } else {
                    null
                }
                detailCache.put("title_$cleanedTitle", detail)
                detailCache.put("${detail.mediaType}_${detail.id}", detail)
                if (overrideSeason != null) {
                    seasonOverrideCache.put(cleanedTitle, overrideSeason)
                } else {
                    seasonOverrideCache.remove(cleanedTitle)
                }
                return TmdbCachedMatch(detail, overrideSeason)
            } catch (e: Exception) {
                Timber.w(e, "读取 TMDB 手动修正缓存失败: $cleanedTitle")
            }
        }
        return null
    }

    fun getDetailByTitle(cleanedTitle: String): TmdbDetail? = getMatchByTitle(cleanedTitle)?.detail

    fun markNegative(cleanedTitle: String) {
        prefs.edit().putLong(negKey(cleanedTitle), System.currentTimeMillis()).apply()
    }

    fun removeNegative(cleanedTitle: String) {
        prefs.edit().remove(negKey(cleanedTitle)).apply()
    }

    fun isNegative(cleanedTitle: String): Boolean {
        // 如果有手动修正记录，绝不判定为负缓存
        if (manualPrefs.contains(cleanedTitle)) return false

        val ts = prefs.getLong(negKey(cleanedTitle), 0L)
        if (ts == 0L) return false
        if (System.currentTimeMillis() - ts > NEGATIVE_TTL_MS) {
            prefs.edit().remove(negKey(cleanedTitle)).apply()
            return false
        }
        return true
    }

    fun clearAll() {
        detailCache.evictAll()
        seasonOverrideCache.evictAll()
        seasonCache.evictAll()
        prefs.edit().clear().apply()
        manualPrefs.edit().clear().apply()
    }

    fun clearMemory() {
        detailCache.evictAll()
        seasonOverrideCache.evictAll()
        seasonCache.evictAll()
    }

    private fun seasonOverrideKey(cleanedTitle: String): String = "$KEY_SEASON_OVERRIDE_PREFIX$cleanedTitle"

    private fun negKey(cleanedTitle: String): String = "$KEY_NEG_PREFIX${cleanedTitle.hashCode()}"
}
