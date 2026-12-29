package com.mewbox.tv.api.ai

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.mewbox.tv.api.sync.KeyStoreCipher
import com.mewbox.tv.api.sync.SecretCipher
import com.mewbox.tv.bean.AiConfig
import com.mewbox.tv.bean.AiProtocol
import com.mewbox.tv.bean.AiProvider
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

private val Context.aiSettingsDataStore by preferencesDataStore(name = "ai_settings")

/**
 * AI 大模型配置持久化仓库。
 * 使用独立 DataStore (`ai_settings`)，API Key 通过 [SecretCipher] AES-GCM 加密后落盘。
 */
@Singleton
class AiConfigRepository internal constructor(
    private val store: DataStore<Preferences>,
    private val cipher: SecretCipher,
) {
    @Inject
    constructor(
        @ApplicationContext context: Context,
        cipher: KeyStoreCipher,
    ) : this(context.aiSettingsDataStore, cipher)

    private val providerKey = stringPreferencesKey("provider")
    private val protocolKey = stringPreferencesKey("protocol")
    private val baseUrlKey = stringPreferencesKey("base_url")
    private val modelIdKey = stringPreferencesKey("model_id")
    private val apiKeyEncKey = stringPreferencesKey("api_key_enc")
    private val episodePurifyKey = booleanPreferencesKey("episode_purify_enabled")
    private val keepResourceSizeKey = booleanPreferencesKey("keep_resource_size")
    private val searchTitlePurifyKey = booleanPreferencesKey("search_title_purify_enabled")

    @Volatile
    private var memoryCachedConfig: AiConfig? = null

    val configFlow: Flow<AiConfig> = store.data.map { prefs ->
        mapConfig(prefs).also { memoryCachedConfig = it }
    }

    suspend fun getConfig(): AiConfig {
        memoryCachedConfig?.let { return it }
        return configFlow.first().also { memoryCachedConfig = it }
    }

    suspend fun saveConfig(config: AiConfig) {
        val normalized = config.copy(
            baseUrl = config.baseUrl.trim(),
            modelId = config.modelId.trim(),
            apiKey = config.apiKey.trim(),
        )
        val encryptedKey = cipher.encrypt(normalized.apiKey)
        memoryCachedConfig = normalized
        store.edit { prefs ->
            prefs[providerKey] = normalized.provider.storageValue
            prefs[protocolKey] = normalized.protocol.storageValue
            prefs[baseUrlKey] = normalized.baseUrl
            prefs[modelIdKey] = normalized.modelId
            prefs[apiKeyEncKey] = encryptedKey
            prefs[episodePurifyKey] = normalized.episodePurifyEnabled
            prefs[keepResourceSizeKey] = normalized.keepResourceSize
            prefs[searchTitlePurifyKey] = normalized.searchTitlePurifyEnabled
        }
    }

    suspend fun setEpisodePurifyEnabled(enabled: Boolean) {
        memoryCachedConfig = memoryCachedConfig?.copy(episodePurifyEnabled = enabled)
        store.edit { prefs ->
            prefs[episodePurifyKey] = enabled
        }
    }

    private fun mapConfig(prefs: Preferences): AiConfig {
        val provider = AiProvider.fromStorage(prefs[providerKey])
        val protocol = prefs[protocolKey]?.let { AiProtocol.fromStorage(it) } ?: provider.defaultProtocol
        val storedBaseUrl = prefs[baseUrlKey]
        val storedModelId = prefs[modelIdKey]
        return AiConfig(
            provider = provider,
            protocol = protocol,
            baseUrl = storedBaseUrl ?: provider.defaultBaseUrl,
            modelId = storedModelId ?: provider.defaultModelId,
            apiKey = cipher.decrypt(prefs[apiKeyEncKey].orEmpty()),
            episodePurifyEnabled = prefs[episodePurifyKey] ?: false,
            keepResourceSize = prefs[keepResourceSizeKey] ?: false,
            searchTitlePurifyEnabled = prefs[searchTitlePurifyKey] ?: false,
        )
    }
}
