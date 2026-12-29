package com.mewbox.tv.api.config

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.mewbox.tv.api.net.HostMapping
import com.mewbox.tv.bean.AppMode
import com.mewbox.tv.bean.ThemeColor
import com.mewbox.tv.bean.ThemeMode
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import javax.inject.Inject
import javax.inject.Singleton

private val Context.dataStore by preferencesDataStore(name = "settings")

/** 全局偏好：本地地址映射、最近一次订阅地址、搜索历史等。 */
@Singleton
class SettingsRepository internal constructor(
    private val store: DataStore<Preferences>,
    private val hostMapping: HostMapping,
) {
    @Inject
    constructor(
        @ApplicationContext context: Context,
        hostMapping: HostMapping,
    ) : this(context.dataStore, hostMapping)
    private val hostKey = stringPreferencesKey("host_mapping")
    private val configUrlKey = stringPreferencesKey("config_url")
    private val configIdKey = stringPreferencesKey("config_id")
    private val searchHistoryKey = stringPreferencesKey("search_history")
    private val doubanUidKey = stringPreferencesKey("douban_uid")
    private val themeModeKey = stringPreferencesKey("theme_mode")
    private val themeColorKey = stringPreferencesKey("theme_color")
    private val appModeKey = stringPreferencesKey("app_mode")

    /** 选集「精简」开关：全局记忆，详情页抽屉与全屏选集面板共用（对齐 MewPlayer）。 */
    private val compactEpisodeKey = booleanPreferencesKey("compact_episode_title")

    /** 详情页 TMDB 剧照选集卡片（✨ 开关）：全局记忆，默认开启。 */
    private val tmdbEpisodeCardsKey = booleanPreferencesKey("tmdb_episode_cards")

    /** 播放中切换后台时自动进入系统画中画小窗，默认开启。 */
    private val autoPipKey = booleanPreferencesKey("auto_pip_enabled")

    private val json = Json { ignoreUnknownKeys = true }

    @Volatile
    var currentConfigUrl: String = ""
        private set

    @Volatile
    var currentConfigId: String = ""
        private set

    @Volatile
    var searchHistory: List<String> = emptyList()
        private set

    val hostMappingFlow: Flow<String> = store.data.map { it[hostKey].orEmpty() }
    val configUrlFlow: Flow<String> = store.data.map { it[configUrlKey].orEmpty() }
    val configIdFlow: Flow<String> = store.data.map { it[configIdKey].orEmpty() }
    val doubanUidFlow: Flow<String> = store.data.map { it[doubanUidKey].orEmpty() }
    val themeModeFlow: Flow<ThemeMode> = store.data.map { ThemeMode.fromStorage(it[themeModeKey]) }
    val themeColorArgbFlow: Flow<Int> = store.data.map { ThemeColor.fromStorage(it[themeColorKey]) }
    val appModeFlow: Flow<AppMode> = store.data.map { AppMode.fromStorage(it[appModeKey]) }
    val compactEpisodeTitleFlow: Flow<Boolean> = store.data.map { it[compactEpisodeKey] ?: false }
    val tmdbEpisodeCardsFlow: Flow<Boolean> = store.data.map { it[tmdbEpisodeCardsKey] ?: true }
    val autoPipEnabledFlow: Flow<Boolean> = store.data.map { it[autoPipKey] ?: true }
    val searchHistoryFlow: Flow<List<String>> = store.data.map { prefs ->
        parseSearchHistory(prefs[searchHistoryKey].orEmpty())
    }

    /** 首次渲染前同步读取一次，避免抽屉打开瞬间按钮状态闪一下。 */
    @Volatile
    var compactEpisodeTitle: Boolean = false
        private set

    /** 首次渲染前同步读取一次，避免详情页加载时卡片形态闪烁。 */
    @Volatile
    var tmdbEpisodeCards: Boolean = true
        private set

    @Volatile
    var currentThemeMode: ThemeMode = ThemeMode.Auto
        private set

    @Volatile
    var currentThemeColorArgb: Int = ThemeColor.DEFAULT_ARGB
        private set

    @Volatile
    var currentAppMode: AppMode = AppMode.Video
        private set

    @Volatile
    var autoPipEnabled: Boolean = true
        private set

    private fun parseSearchHistory(raw: String): List<String> {
        if (raw.isBlank()) return emptyList()
        return runCatching {
            json.decodeFromString<List<String>>(raw)
        }.getOrDefault(emptyList())
    }

    /** 启动时把持久化的映射与搜索历史装载进内存。 */
    suspend fun load() {
        val prefs = store.data.first()
        val saved = prefs[hostKey].orEmpty()
        currentConfigUrl = prefs[configUrlKey].orEmpty()
        currentConfigId = prefs[configIdKey].orEmpty()
        compactEpisodeTitle = prefs[compactEpisodeKey] ?: false
        tmdbEpisodeCards = prefs[tmdbEpisodeCardsKey] ?: true
        currentThemeMode = ThemeMode.fromStorage(prefs[themeModeKey])
        currentThemeColorArgb = ThemeColor.fromStorage(prefs[themeColorKey])
        currentAppMode = AppMode.fromStorage(prefs[appModeKey])
        autoPipEnabled = prefs[autoPipKey] ?: true
        searchHistory = parseSearchHistory(prefs[searchHistoryKey].orEmpty())
        // 容错处理：若残留废弃的 10.0.2.2 模拟器旧映射，自动清除，优先使用 App 本地内置 Node.js 服务
        if (saved == "10.0.2.2") {
            setHostMapping("")
        } else {
            hostMapping.target = saved
        }
    }

    suspend fun setHostMapping(value: String) {
        val v = value.trim()
        hostMapping.target = v
        store.edit { it[hostKey] = v }
    }

    suspend fun setConfigUrl(url: String) {
        val v = url.trim()
        currentConfigUrl = v
        store.edit { it[configUrlKey] = v }
    }

    suspend fun setConfigId(id: String) {
        val v = id.trim()
        currentConfigId = v
        store.edit { it[configIdKey] = v }
    }

    suspend fun setActiveConfig(url: String, id: String) {
        val u = url.trim()
        val i = id.trim()
        currentConfigUrl = u
        currentConfigId = i
        store.edit {
            it[configUrlKey] = u
            it[configIdKey] = i
        }
    }

    suspend fun setCompactEpisodeTitle(value: Boolean) {
        compactEpisodeTitle = value
        store.edit { it[compactEpisodeKey] = value }
    }

    suspend fun setTmdbEpisodeCards(value: Boolean) {
        tmdbEpisodeCards = value
        store.edit { it[tmdbEpisodeCardsKey] = value }
    }

    /** 保存豆瓣个人 uid（传入值应为 normalizeDoubanUid 归一化后的纯数字）。 */
    suspend fun setDoubanUid(uid: String) {
        val v = uid.trim()
        store.edit { it[doubanUidKey] = v }
    }

    suspend fun setThemeMode(mode: ThemeMode) {
        currentThemeMode = mode
        store.edit { it[themeModeKey] = mode.storageValue }
    }

    suspend fun setThemeColorArgb(argb: Int) {
        val normalized = ThemeColor.normalizeArgb(argb)
        currentThemeColorArgb = normalized
        store.edit { it[themeColorKey] = ThemeColor.toHexRgb(normalized) }
    }

    suspend fun setAppMode(mode: AppMode) {
        currentAppMode = mode
        store.edit { it[appModeKey] = mode.storageValue }
    }

    suspend fun setAutoPipEnabled(enabled: Boolean) {
        autoPipEnabled = enabled
        store.edit { it[autoPipKey] = enabled }
    }

    suspend fun addSearchHistory(keyword: String) {
        val kw = keyword.trim()
        if (kw.isBlank()) return
        store.edit { prefs ->
            val current = parseSearchHistory(prefs[searchHistoryKey].orEmpty())
            val updated = (listOf(kw) + current.filter { it != kw }).take(20)
            searchHistory = updated
            prefs[searchHistoryKey] = json.encodeToString(updated)
        }
    }

    suspend fun deleteSearchHistory(keyword: String) {
        store.edit { prefs ->
            val current = parseSearchHistory(prefs[searchHistoryKey].orEmpty())
            val updated = current.filter { it != keyword }
            searchHistory = updated
            prefs[searchHistoryKey] = json.encodeToString(updated)
        }
    }

    suspend fun clearSearchHistory() {
        searchHistory = emptyList()
        store.edit { prefs ->
            prefs.remove(searchHistoryKey)
        }
    }

    companion object {
        private val DOUBAN_PEOPLE_PATTERN = Regex("""people/(\d+)""")

        /**
         * 归一化豆瓣 uid 输入：纯数字直接通过；粘贴个人主页链接时提取 people 段数字；
         * 输入合法返回 uid（空输入返回空串代表清除），无法识别返回 null。
         */
        fun normalizeDoubanUid(input: String): String? {
            val trimmed = input.trim()
            if (trimmed.isEmpty()) return ""
            if (trimmed.all { it.isDigit() }) return trimmed
            return DOUBAN_PEOPLE_PATTERN.find(trimmed)?.groupValues?.getOrNull(1)
        }
    }
}
