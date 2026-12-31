package com.mewbox.tv.api.ai

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import com.mewbox.tv.api.sync.SecretCipher
import com.mewbox.tv.bean.AiConfig
import com.mewbox.tv.bean.AiProtocol
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AiConfigRepositoryTest {

    private class FakeCipher : SecretCipher {
        override fun encrypt(plainText: String): String = if (plainText.isEmpty()) "" else "enc:$plainText"
        override fun decrypt(cipherText: String): String = cipherText.removePrefix("enc:")
    }

    private class InMemoryPreferencesDataStore(
        initial: Preferences = emptyPreferences(),
    ) : DataStore<Preferences> {
        private val state = MutableStateFlow(initial)
        override val data: Flow<Preferences> = state

        override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences =
            state.updateAndGet { current -> transform(current) }
    }

    @Test
    fun `empty store returns blank custom defaults without remote model`() = runBlocking {
        val store = InMemoryPreferencesDataStore()
        val repo = AiConfigRepository(store, FakeCipher())

        val config = repo.getConfig()

        assertEquals(AiConfig(), config)
        assertEquals(AiProtocol.OPENAI_CHAT, config.protocol)
        assertEquals("", config.baseUrl)
        assertEquals("", config.modelId)
        assertEquals("", config.apiKey)
        assertFalse(config.hasRemoteModel)
    }

    @Test
    fun `legacy provider key is ignored while keeping saved configuration`() = runBlocking {
        val store = InMemoryPreferencesDataStore()
        val providerKey = stringPreferencesKey("provider")
        store.edit { prefs ->
            prefs[providerKey] = "gemini"
            prefs[stringPreferencesKey("protocol")] = AiProtocol.GOOGLE_GEMINI.storageValue
            prefs[stringPreferencesKey("base_url")] = "https://custom.example.com/v1beta"
            prefs[stringPreferencesKey("model_id")] = "custom-gemini-model"
            prefs[stringPreferencesKey("api_key_enc")] = "enc:sk-legacy"
            prefs[booleanPreferencesKey("episode_purify_enabled")] = true
            prefs[booleanPreferencesKey("keep_resource_size")] = true
            prefs[booleanPreferencesKey("search_title_purify_enabled")] = false
        }

        val repo = AiConfigRepository(store, FakeCipher())
        val loaded = repo.getConfig()

        assertEquals(AiProtocol.GOOGLE_GEMINI, loaded.protocol)
        assertEquals("https://custom.example.com/v1beta", loaded.baseUrl)
        assertEquals("custom-gemini-model", loaded.modelId)
        assertEquals("sk-legacy", loaded.apiKey)
        assertTrue(loaded.episodePurifyEnabled)
        assertTrue(loaded.keepResourceSize)
        assertFalse(loaded.searchTitlePurifyEnabled)
        assertTrue(loaded.hasRemoteModel)

        val updated = loaded.copy(
            protocol = AiProtocol.OPENAI_CHAT,
            baseUrl = "https://api.custom.dev/v1",
            modelId = "my-model",
        )
        repo.saveConfig(updated)
        val reloaded = repo.configFlow.first()
        assertEquals(updated, reloaded)
    }

    @Test
    fun `legacy provider key without base url or model id falls back to blank custom values`() = runBlocking {
        val store = InMemoryPreferencesDataStore()
        val providerKey = stringPreferencesKey("provider")
        store.edit { prefs ->
            prefs[providerKey] = "openai"
        }

        val repo = AiConfigRepository(store, FakeCipher())
        val loaded = repo.getConfig()

        assertEquals(AiProtocol.OPENAI_CHAT, loaded.protocol)
        assertEquals("", loaded.baseUrl)
        assertEquals("", loaded.modelId)
        assertEquals("", loaded.apiKey)
        assertFalse(loaded.hasRemoteModel)

        repo.saveConfig(loaded.copy(modelId = "custom-id"))
        assertEquals("custom-id", repo.getConfig().modelId)
        assertEquals("openai", store.data.first()[providerKey])
    }
}
