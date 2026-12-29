package com.mewbox.tv.api.smb

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.mewbox.tv.api.sync.KeyStoreCipher
import com.mewbox.tv.api.sync.SecretCipher
import com.mewbox.tv.bean.SmbConnectionConfig
import com.mewbox.tv.bean.SmbLastLocation
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.json.Json
import timber.log.Timber
import javax.inject.Inject
import javax.inject.Singleton

private val Context.smbDataStore by preferencesDataStore(name = "smb_config")

/**
 * SMB 连接配置持久化仓储。
 * 使用独立 DataStore (`smb_config`)，密码通过 [SecretCipher] 加密后落盘，严禁记录明文。
 */
@Singleton
class SmbConfigRepository internal constructor(
    private val store: DataStore<Preferences>,
    private val cipher: SecretCipher,
) {
    @Inject
    constructor(
        @ApplicationContext context: Context,
        cipher: KeyStoreCipher,
    ) : this(context.smbDataStore, cipher)

    private val connectionsKey = stringPreferencesKey("connections_json")
    private val lastLocationsKey = stringPreferencesKey("last_locations_json")

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    val connectionsFlow: Flow<List<SmbConnectionConfig>> = store.data.map(::decodeConnections)

    suspend fun getConnections(): List<SmbConnectionConfig> = decodeConnections(store.data.first())

    suspend fun getConnection(id: String): SmbConnectionConfig? =
        getConnections().firstOrNull { it.id == id }

    suspend fun upsertConnection(config: SmbConnectionConfig) {
        val sanitized = config.copy(
            name = config.name.trim(),
            host = config.host.trim(),
            port = config.port.takeIf { it in 1..65535 } ?: SmbConnectionConfig.DEFAULT_PORT,
            shareName = config.shareName.trim().trim('/', '\\'),
            domain = config.domain.trim(),
            username = config.username.trim(),
        )
        store.edit { prefs ->
            val current = decodeConnections(prefs).toMutableList()
            val idx = current.indexOfFirst { it.id == sanitized.id }
            if (idx >= 0) {
                current[idx] = sanitized
            } else {
                current.add(sanitized)
            }
            prefs[connectionsKey] = encodeConnections(current)
        }
    }

    suspend fun deleteConnection(id: String) {
        store.edit { prefs ->
            val current = decodeConnections(prefs).filterNot { it.id == id }
            prefs[connectionsKey] = encodeConnections(current)
            val locations = decodeLastLocations(prefs).toMutableMap()
            if (locations.remove(id) != null) {
                prefs[lastLocationsKey] = json.encodeToString(locations)
            }
        }
    }

    suspend fun getLastLocation(connectionId: String): SmbLastLocation? {
        if (connectionId.isBlank()) return null
        return decodeLastLocations(store.data.first())[connectionId]
    }

    suspend fun saveLastLocation(connectionId: String, shareName: String, path: String) {
        val cleanShare = shareName.trim().trim('/', '\\')
        if (connectionId.isBlank() || cleanShare.isEmpty()) return
        val normalizedPath = SmbClientManager.normalizeSmbPath(path)
        store.edit { prefs ->
            val locations = decodeLastLocations(prefs).toMutableMap()
            locations[connectionId] = SmbLastLocation(shareName = cleanShare, path = normalizedPath)
            prefs[lastLocationsKey] = json.encodeToString(locations)
        }
    }

    suspend fun clearLastLocation(connectionId: String) {
        if (connectionId.isBlank()) return
        store.edit { prefs ->
            val locations = decodeLastLocations(prefs).toMutableMap()
            if (locations.remove(connectionId) != null) {
                prefs[lastLocationsKey] = json.encodeToString(locations)
            }
        }
    }

    private fun decodeLastLocations(prefs: Preferences): Map<String, SmbLastLocation> {
        val raw = prefs[lastLocationsKey].orEmpty()
        if (raw.isBlank()) return emptyMap()
        return try {
            json.decodeFromString<Map<String, SmbLastLocation>>(raw)
        } catch (e: Exception) {
            Timber.w(e, "解析 SMB 上次浏览位置失败，已忽略")
            emptyMap()
        }
    }

    private fun encodeConnections(list: List<SmbConnectionConfig>): String {
        val encrypted = list.map { item ->
            item.copy(password = cipher.encrypt(item.password))
        }
        return json.encodeToString(encrypted)
    }

    private fun decodeConnections(prefs: Preferences): List<SmbConnectionConfig> {
        val raw = prefs[connectionsKey].orEmpty()
        if (raw.isBlank()) return emptyList()
        return try {
            json.decodeFromString<List<SmbConnectionConfig>>(raw).map { item ->
                item.copy(password = cipher.decrypt(item.password))
            }
        } catch (e: Exception) {
            Timber.w(e, "解析 SMB 连接配置失败，已返回空列表")
            emptyList()
        }
    }
}
