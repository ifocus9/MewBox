package com.mewbox.tv.api.sync

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.mewbox.tv.bean.SyncMetadata
import com.mewbox.tv.bean.WebDavConfig
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

private val Context.webDavDataStore by preferencesDataStore(name = "webdav_sync")

/**
 * WebDAV 同步配置与元数据持久化仓储。
 * 使用独立 DataStore (`webdav_sync`)，密码通过 [SecretCipher] 加密后保存。
 */
@Singleton
class WebDavConfigRepository internal constructor(
    private val store: DataStore<Preferences>,
    private val cipher: SecretCipher,
) {
    @Inject
    constructor(
        @ApplicationContext context: Context,
        cipher: KeyStoreCipher,
    ) : this(context.webDavDataStore, cipher)

    private val enabledKey = booleanPreferencesKey("enabled")
    private val serverUrlKey = stringPreferencesKey("server_url")
    private val usernameKey = stringPreferencesKey("username")
    private val passwordEncKey = stringPreferencesKey("password_enc")
    private val remoteDirKey = stringPreferencesKey("remote_dir")
    private val autoSyncKey = booleanPreferencesKey("auto_sync")
    private val syncPlaybackHistoryKey = booleanPreferencesKey("sync_playback_history")

    private val archiveEtagKey = stringPreferencesKey("archive_etag")
    private val backupEtagKey = stringPreferencesKey("backup_etag")
    private val archiveDirtyKey = booleanPreferencesKey("archive_dirty")
    private val backupDirtyKey = booleanPreferencesKey("backup_dirty")
    private val lastSyncAtKey = longPreferencesKey("last_sync_at")
    private val backoffUntilKey = longPreferencesKey("backoff_until")
    private val consecutiveFailuresKey = intPreferencesKey("consecutive_failures")
    private val lastMonthlyBackupYmKey = stringPreferencesKey("last_monthly_backup_ym")
    private val legacyBackfilledKey = booleanPreferencesKey("legacy_backfilled")

    val configFlow: Flow<WebDavConfig> = store.data.map(::mapConfig)

    val metadataFlow: Flow<SyncMetadata> = store.data.map(::mapMetadata)

    suspend fun getConfig(): WebDavConfig = mapConfig(store.data.first())

    suspend fun getMetadata(): SyncMetadata = mapMetadata(store.data.first())

    suspend fun saveConfig(config: WebDavConfig) {
        val normalizedDir = normalizeRemoteDir(config.remoteDir)
        val encryptedPwd = cipher.encrypt(config.password)
        store.edit { prefs ->
            val oldServer = prefs[serverUrlKey].orEmpty()
            val oldDir = prefs[remoteDirKey].orEmpty()
            val oldUser = prefs[usernameKey].orEmpty()
            val endpointChanged = oldServer != config.serverUrl.trim() ||
                oldDir != normalizedDir ||
                oldUser != config.username.trim()

            prefs[enabledKey] = config.enabled
            prefs[serverUrlKey] = config.serverUrl.trim().ifBlank { WebDavConfig.DEFAULT_SERVER_URL }
            prefs[usernameKey] = config.username.trim()
            prefs[passwordEncKey] = encryptedPwd
            prefs[remoteDirKey] = normalizedDir
            prefs[autoSyncKey] = config.autoSync
            prefs[syncPlaybackHistoryKey] = config.syncPlaybackHistory

            if (endpointChanged) {
                // 更换账号/目录后清除旧 ETag 与退避窗口，并标记本地需重新对齐合并
                prefs.remove(archiveEtagKey)
                prefs.remove(backupEtagKey)
                prefs[backoffUntilKey] = 0L
                prefs[consecutiveFailuresKey] = 0
            }
        }
    }

    suspend fun markArchiveDirty() {
        store.edit { it[archiveDirtyKey] = true }
    }

    suspend fun markBackupDirty() {
        store.edit { it[backupDirtyKey] = true }
    }

    suspend fun recordArchiveSyncSuccess(etag: String?, nowMs: Long) {
        store.edit { prefs ->
            if (!etag.isNullOrBlank()) {
                prefs[archiveEtagKey] = etag
            }
            prefs[archiveDirtyKey] = false
            prefs[lastSyncAtKey] = nowMs
            prefs[backoffUntilKey] = 0L
            prefs[consecutiveFailuresKey] = 0
        }
    }

    suspend fun recordBackupSyncSuccess(etag: String?, nowMs: Long) {
        store.edit { prefs ->
            if (!etag.isNullOrBlank()) {
                prefs[backupEtagKey] = etag
            }
            prefs[backupDirtyKey] = false
            prefs[lastSyncAtKey] = nowMs
            prefs[backoffUntilKey] = 0L
            prefs[consecutiveFailuresKey] = 0
        }
    }

    suspend fun updateLastSyncAt(nowMs: Long) {
        store.edit { prefs ->
            prefs[lastSyncAtKey] = nowMs
            prefs[backoffUntilKey] = 0L
            prefs[consecutiveFailuresKey] = 0
        }
    }

    suspend fun recordRateLimit(backoffUntilMs: Long, consecutiveFailures: Int) {
        store.edit { prefs ->
            prefs[backoffUntilKey] = backoffUntilMs
            prefs[consecutiveFailuresKey] = consecutiveFailures
        }
    }

    suspend fun clearBackoff() {
        store.edit { prefs ->
            prefs[backoffUntilKey] = 0L
            prefs[consecutiveFailuresKey] = 0
        }
    }

    suspend fun clearEtags() {
        store.edit { prefs ->
            prefs.remove(archiveEtagKey)
            prefs.remove(backupEtagKey)
        }
    }

    suspend fun setLastMonthlyBackupYm(ym: String) {
        store.edit { it[lastMonthlyBackupYmKey] = ym }
    }

    suspend fun isLegacyBackfilled(): Boolean = store.data.first()[legacyBackfilledKey] ?: false

    suspend fun markLegacyBackfilled() {
        store.edit { it[legacyBackfilledKey] = true }
    }

    private fun mapConfig(prefs: Preferences): WebDavConfig = WebDavConfig(
        enabled = prefs[enabledKey] ?: false,
        serverUrl = prefs[serverUrlKey]?.ifBlank { WebDavConfig.DEFAULT_SERVER_URL }
            ?: WebDavConfig.DEFAULT_SERVER_URL,
        username = prefs[usernameKey].orEmpty(),
        password = cipher.decrypt(prefs[passwordEncKey].orEmpty()),
        remoteDir = prefs[remoteDirKey]?.ifBlank { WebDavConfig.DEFAULT_REMOTE_DIR }
            ?: WebDavConfig.DEFAULT_REMOTE_DIR,
        autoSync = prefs[autoSyncKey] ?: true,
        syncPlaybackHistory = prefs[syncPlaybackHistoryKey] ?: true,
    )

    private fun mapMetadata(prefs: Preferences): SyncMetadata = SyncMetadata(
        archiveEtag = prefs[archiveEtagKey].orEmpty(),
        backupEtag = prefs[backupEtagKey].orEmpty(),
        archiveDirty = prefs[archiveDirtyKey] ?: false,
        backupDirty = prefs[backupDirtyKey] ?: false,
        lastSyncAt = prefs[lastSyncAtKey] ?: 0L,
        backoffUntil = prefs[backoffUntilKey] ?: 0L,
        consecutiveFailures = prefs[consecutiveFailuresKey] ?: 0,
        lastMonthlyBackupYm = prefs[lastMonthlyBackupYmKey].orEmpty(),
        legacyBackfilled = prefs[legacyBackfilledKey] ?: false,
    )

    companion object {
        fun normalizeRemoteDir(raw: String): String {
            val segments = raw.trim()
                .split('/')
                .map { it.trim() }
                .filter { it.isNotEmpty() }
            return if (segments.isEmpty()) {
                WebDavConfig.DEFAULT_REMOTE_DIR
            } else {
                "/" + segments.joinToString("/")
            }
        }
    }
}
