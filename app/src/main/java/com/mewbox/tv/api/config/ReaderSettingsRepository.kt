package com.mewbox.tv.api.config

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.mewbox.tv.bean.BookshelfLayoutMode
import com.mewbox.tv.bean.EdgeVoice
import com.mewbox.tv.bean.OpenAiTtsConfig
import com.mewbox.tv.bean.ReaderPageMode
import com.mewbox.tv.bean.ReaderPaperTheme
import com.mewbox.tv.bean.ReaderSettings
import com.mewbox.tv.bean.TtsEngineType
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import timber.log.Timber
import javax.inject.Inject
import javax.inject.Singleton

private val Context.readerDataStore by preferencesDataStore(name = "reader_settings")

/** 阅读器排版与听书语音偏好仓库（与影视 SettingsRepository 独立存储） */
@Singleton
class ReaderSettingsRepository internal constructor(
    private val store: DataStore<Preferences>,
) {
    @Inject
    constructor(
        @ApplicationContext context: Context,
    ) : this(context.readerDataStore)

    private val fontSizeKey = floatPreferencesKey("font_size_sp")
    private val lineHeightKey = floatPreferencesKey("line_height_multiplier")
    private val pageModeKey = stringPreferencesKey("page_mode")
    private val paperThemeKey = stringPreferencesKey("paper_theme")
    private val bookshelfLayoutKey = stringPreferencesKey("bookshelf_layout")
    private val ttsEngineKey = stringPreferencesKey("tts_engine")
    private val edgeNarratorKey = stringPreferencesKey("edge_narrator_voice")
    private val edgeDialogEnabledKey = booleanPreferencesKey("edge_dialog_enabled")
    private val edgeDialogKey = stringPreferencesKey("edge_dialog_voice")
    private val systemTtsPkgKey = stringPreferencesKey("system_tts_pkg")
    private val ttsRateKey = floatPreferencesKey("tts_rate")
    private val openAiConfigKey = stringPreferencesKey("openai_tts_config")

    private val json = Json { ignoreUnknownKeys = true }

    val settingsFlow: Flow<ReaderSettings> = store.data.map { prefs ->
        ReaderSettings(
            fontSizeSp = (prefs[fontSizeKey] ?: 19f).coerceIn(14f, 32f),
            lineHeightMultiplier = (prefs[lineHeightKey] ?: 1.65f).coerceIn(1.2f, 2.3f),
            pageMode = ReaderPageMode.fromStorage(prefs[pageModeKey]),
            paperTheme = ReaderPaperTheme.fromStorage(prefs[paperThemeKey]),
            bookshelfLayout = BookshelfLayoutMode.fromStorage(prefs[bookshelfLayoutKey]),
            ttsEngine = TtsEngineType.fromStorage(prefs[ttsEngineKey]),
            edgeNarratorVoice = prefs[edgeNarratorKey]?.takeIf { it.isNotBlank() }
                ?: EdgeVoice.DEFAULT_NARRATOR_ID,
            edgeDialogVoiceEnabled = prefs[edgeDialogEnabledKey] ?: false,
            edgeDialogVoice = prefs[edgeDialogKey]?.takeIf { it.isNotBlank() }
                ?: EdgeVoice.DEFAULT_DIALOG_ID,
            systemTtsEnginePkg = prefs[systemTtsPkgKey].orEmpty(),
            ttsRate = (prefs[ttsRateKey] ?: 1.0f).coerceIn(0.5f, 2.5f),
            openAiConfig = parseOpenAiConfig(prefs[openAiConfigKey].orEmpty()),
        )
    }

    private fun parseOpenAiConfig(raw: String): OpenAiTtsConfig {
        if (raw.isBlank()) return OpenAiTtsConfig()
        return runCatching { json.decodeFromString<OpenAiTtsConfig>(raw) }
            .onFailure { Timber.w(it, "解析 OpenAI TTS 配置失败，回退默认值") }
            .getOrDefault(OpenAiTtsConfig())
    }

    suspend fun setFontSizeSp(size: Float) {
        val clamped = size.coerceIn(14f, 32f)
        store.edit { it[fontSizeKey] = clamped }
    }

    suspend fun setLineHeightMultiplier(multiplier: Float) {
        val clamped = multiplier.coerceIn(1.2f, 2.3f)
        store.edit { it[lineHeightKey] = clamped }
    }

    suspend fun setPageMode(mode: ReaderPageMode) {
        store.edit { it[pageModeKey] = mode.storageValue }
    }

    suspend fun setPaperTheme(theme: ReaderPaperTheme) {
        store.edit { it[paperThemeKey] = theme.storageValue }
    }

    suspend fun setBookshelfLayout(mode: BookshelfLayoutMode) {
        store.edit { it[bookshelfLayoutKey] = mode.storageValue }
    }

    suspend fun setTtsEngine(engine: TtsEngineType) {
        store.edit { it[ttsEngineKey] = engine.storageValue }
    }

    suspend fun setEdgeNarratorVoice(voiceId: String) {
        store.edit { it[edgeNarratorKey] = voiceId.trim() }
    }

    suspend fun setEdgeDialogVoiceEnabled(enabled: Boolean) {
        store.edit { it[edgeDialogEnabledKey] = enabled }
    }

    suspend fun setEdgeDialogVoice(voiceId: String) {
        store.edit { it[edgeDialogKey] = voiceId.trim() }
    }

    suspend fun setSystemTtsEnginePkg(pkg: String) {
        store.edit { it[systemTtsPkgKey] = pkg.trim() }
    }

    suspend fun setTtsRate(rate: Float) {
        val clamped = rate.coerceIn(0.5f, 2.5f)
        store.edit { it[ttsRateKey] = clamped }
    }

    suspend fun setOpenAiConfig(config: OpenAiTtsConfig) {
        val normalized = config.copy(
            baseUrl = config.baseUrl.trim(),
            apiKey = config.apiKey.trim(),
            model = config.model.trim().ifBlank { "tts-1" },
            voice = config.voice.trim().ifBlank { "alloy" },
        )
        store.edit { it[openAiConfigKey] = json.encodeToString(normalized) }
    }
}
