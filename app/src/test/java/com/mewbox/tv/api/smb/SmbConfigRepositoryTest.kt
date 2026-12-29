package com.mewbox.tv.api.smb

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import com.mewbox.tv.api.sync.SecretCipher
import com.mewbox.tv.bean.SmbConnectionConfig
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SmbConfigRepositoryTest {

    private class FakeCipher : SecretCipher {
        override fun encrypt(plainText: String): String =
            if (plainText.isEmpty()) "" else "enc:$plainText"

        override fun decrypt(cipherText: String): String =
            if (cipherText.startsWith("enc:")) cipherText.removePrefix("enc:") else ""
    }

    private class InMemoryPreferencesDataStore : DataStore<Preferences> {
        private val state = MutableStateFlow(emptyPreferences())
        private val mutex = Mutex()

        override val data: Flow<Preferences> = state

        override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences {
            return mutex.withLock {
                val updated = transform(state.value)
                state.value = updated
                updated
            }
        }
    }

    @Test
    fun `upsertConnection encrypts password in store and decrypts on read`() = runTest {
        val store = InMemoryPreferencesDataStore()
        val repo = SmbConfigRepository(store, FakeCipher())

        val config = SmbConnectionConfig(
            id = "pc-1",
            name = " 书房电脑 ",
            host = " 192.168.1.50 ",
            port = 445,
            shareName = "/Movies\\",
            username = " alice ",
            password = "secret-password",
            isGuest = false,
        )
        repo.upsertConnection(config)

        val loaded = repo.getConnection("pc-1")
        assertNotNull(loaded)
        assertEquals("书房电脑", loaded?.name)
        assertEquals("192.168.1.50", loaded?.host)
        assertEquals("Movies", loaded?.shareName)
        assertEquals("alice", loaded?.username)
        assertEquals("secret-password", loaded?.password)

        // 验证持久化 JSON 中仅保存密文，不含明文密码
        val rawJson = store.data.first()[stringPreferencesKey("connections_json")].orEmpty()
        assertTrue(rawJson.contains("enc:secret-password"))
        assertFalse(rawJson.contains("\"password\":\"secret-password\""))

        // 更新同一 ID 并删除
        val existing = requireNotNull(loaded) { "expected saved SMB connection" }
        repo.upsertConnection(existing.copy(name = "客厅电脑", port = 1445))
        val updated = repo.getConnections()
        assertEquals(1, updated.size)
        assertEquals("客厅电脑", updated.first().name)
        assertEquals(1445, updated.first().port)

        repo.deleteConnection("pc-1")
        assertNull(repo.getConnection("pc-1"))
        assertTrue(repo.getConnections().isEmpty())
    }

    @Test
    fun `last location persists per connection and clears on delete`() = runTest {
        val store = InMemoryPreferencesDataStore()
        val repo = SmbConfigRepository(store, FakeCipher())

        repo.upsertConnection(SmbConnectionConfig(id = "pc-1", host = "192.168.1.50"))
        assertNull(repo.getLastLocation("pc-1"))

        repo.saveLastLocation("pc-1", "/Movies\\", "/2025/SciFi\\")
        val saved = repo.getLastLocation("pc-1")
        assertNotNull(saved)
        assertEquals("Movies", saved?.shareName)
        assertEquals("2025\\SciFi", saved?.path)

        repo.clearLastLocation("pc-1")
        assertNull(repo.getLastLocation("pc-1"))

        repo.saveLastLocation("pc-1", "Movies", "Anime")
        assertNotNull(repo.getLastLocation("pc-1"))
        repo.deleteConnection("pc-1")
        assertNull(repo.getLastLocation("pc-1"))
    }
}
