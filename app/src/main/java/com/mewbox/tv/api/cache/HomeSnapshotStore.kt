package com.mewbox.tv.api.cache

import android.content.Context
import com.mewbox.tv.bean.Vod
import com.mewbox.tv.bean.VodClass
import com.mewbox.tv.bean.VodFilter
import com.mewbox.tv.bean.VodFilterValue
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import timber.log.Timber
import java.io.File
import java.security.MessageDigest
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 首页本地快照模型（用于冷启动 / 切站先渲染，再后台静默刷新）。
 */
data class HomeSnapshot(
    val configUrl: String,
    val siteKey: String,
    val classes: List<VodClass>,
    val filtersByClass: Map<String, List<VodFilter>>,
    val selectedClassId: String,
    val items: List<Vod>,
    val page: Int,
    val pageCount: Int,
    val savedAtMs: Long,
)

/**
 * 首页本地快照持久化存储：
 * - 按 `configUrl + siteKey` 哈希落盘 JSON，写入采用 `.tmp` + `renameTo` 原子替换
 * - 内置 24 小时 TTL 过期自动清理与最多 20 个文件容量上限裁剪
 * - 任何损坏或非法 JSON 均安全降级返回 null 并清理坏文件，不向外抛异常
 */
@Singleton
class HomeSnapshotStore internal constructor(
    private val snapshotDir: File,
    private val clockMs: () -> Long = System::currentTimeMillis,
) {
    @Inject
    constructor(@ApplicationContext context: Context) : this(
        snapshotDir = File(context.cacheDir, SNAPSHOT_DIR_NAME),
        clockMs = System::currentTimeMillis,
    )

    companion object {
        private const val SNAPSHOT_DIR_NAME = "home_snapshots"
        private const val SNAPSHOT_VERSION = 1
        const val MAX_SNAPSHOT_AGE_MS = 24L * 60 * 60 * 1000L
        const val MAX_SNAPSHOT_ITEMS = 60
        const val MAX_SNAPSHOT_FILES = 20
    }

    @Serializable
    private data class VodFilterValueDto(
        val n: String = "",
        val v: String = "",
    )

    @Serializable
    private data class VodFilterDto(
        val key: String = "",
        val name: String = "",
        val init: String? = null,
        val values: List<VodFilterValueDto> = emptyList(),
    )

    @Serializable
    private data class VodClassDto(
        val typeId: String = "",
        val typeName: String = "",
        val filters: List<VodFilterDto> = emptyList(),
    )

    @Serializable
    private data class SnapshotVodDto(
        val vodId: String = "",
        val vodName: String = "",
        val vodPic: String = "",
        val vodRemarks: String = "",
        val siteKey: String = "",
        val siteName: String = "",
        val action: String = "",
    )

    @Serializable
    private data class HomeSnapshotDto(
        val version: Int = SNAPSHOT_VERSION,
        val configUrl: String = "",
        val siteKey: String = "",
        val classes: List<VodClassDto> = emptyList(),
        val filtersByClass: Map<String, List<VodFilterDto>> = emptyMap(),
        val selectedClassId: String = "",
        val items: List<SnapshotVodDto> = emptyList(),
        val page: Int = 1,
        val pageCount: Int = 1,
        val savedAtMs: Long = 0L,
    )

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = false
        isLenient = true
    }

    private val ioLock = Any()

    fun load(configUrl: String, siteKey: String): HomeSnapshot? {
        if (siteKey.isBlank()) return null
        synchronized(ioLock) {
            val file = fileFor(configUrl, siteKey)
            if (!file.isFile) return null
            return try {
                val raw = file.readText(Charsets.UTF_8)
                val dto = json.decodeFromString(HomeSnapshotDto.serializer(), raw)
                if (dto.version != SNAPSHOT_VERSION || dto.siteKey != siteKey || dto.configUrl != configUrl) {
                    file.delete()
                    return null
                }
                val age = clockMs() - dto.savedAtMs
                if (dto.savedAtMs <= 0L || age < 0L || age > MAX_SNAPSHOT_AGE_MS) {
                    file.delete()
                    return null
                }
                if (dto.classes.isEmpty() && dto.items.isEmpty()) {
                    file.delete()
                    return null
                }
                dto.toDomain()
            } catch (e: Exception) {
                Timber.w(e, "读取首页快照失败，已清理损坏文件: %s", file.name)
                runCatching { file.delete() }
                null
            }
        }
    }

    fun save(snapshot: HomeSnapshot) {
        if (snapshot.siteKey.isBlank()) return
        if (snapshot.classes.isEmpty() && snapshot.items.isEmpty()) return
        synchronized(ioLock) {
            try {
                if (!snapshotDir.exists() && !snapshotDir.mkdirs()) {
                    return
                }
                val effectiveSavedAt = if (snapshot.savedAtMs > 0L) snapshot.savedAtMs else clockMs()
                val dto = snapshot.toDto(effectiveSavedAt)
                val encoded = json.encodeToString(HomeSnapshotDto.serializer(), dto)
                val target = fileFor(snapshot.configUrl, snapshot.siteKey)
                val tmp = File(snapshotDir, "${target.name}.tmp")
                tmp.writeText(encoded, Charsets.UTF_8)
                if (target.exists() && !target.delete()) {
                    Timber.w("替换旧首页快照失败: %s", target.name)
                }
                if (!tmp.renameTo(target)) {
                    target.writeText(encoded, Charsets.UTF_8)
                    tmp.delete()
                }
                target.setLastModified(effectiveSavedAt)
                trimLocked()
            } catch (e: Exception) {
                Timber.w(e, "保存首页快照失败: siteKey=%s", snapshot.siteKey)
            }
        }
    }

    fun clear() {
        synchronized(ioLock) {
            val files = snapshotDir.listFiles() ?: return
            for (file in files) {
                runCatching { file.delete() }
            }
        }
    }

    private fun trimLocked() {
        val allFiles = snapshotDir.listFiles() ?: return
        val jsonFiles = allFiles.filter { it.isFile && it.name.endsWith(".json") }
        if (jsonFiles.size <= MAX_SNAPSHOT_FILES) return
        val toRemove = jsonFiles
            .sortedWith(compareBy<File> { it.lastModified() }.thenBy { it.name })
            .take(jsonFiles.size - MAX_SNAPSHOT_FILES)
        for (file in toRemove) {
            runCatching { file.delete() }
        }
    }

    private fun fileFor(configUrl: String, siteKey: String): File {
        val digest = md5("$configUrl|$siteKey")
        return File(snapshotDir, "$digest.json")
    }

    private fun md5(input: String): String {
        val bytes = MessageDigest.getInstance("MD5").digest(input.toByteArray(Charsets.UTF_8))
        val sb = StringBuilder(bytes.size * 2)
        for (b in bytes) {
            val v = b.toInt() and 0xFF
            if (v < 0x10) sb.append('0')
            sb.append(v.toString(16))
        }
        return sb.toString()
    }

    private fun HomeSnapshot.toDto(effectiveSavedAt: Long): HomeSnapshotDto = HomeSnapshotDto(
        version = SNAPSHOT_VERSION,
        configUrl = configUrl,
        siteKey = siteKey,
        classes = classes.map { it.toDto() },
        filtersByClass = filtersByClass.mapValues { (_, list) -> list.map { it.toDto() } },
        selectedClassId = selectedClassId,
        items = items.take(MAX_SNAPSHOT_ITEMS).map { vod ->
            SnapshotVodDto(
                vodId = vod.vodId,
                vodName = vod.vodName,
                vodPic = vod.vodPic,
                vodRemarks = vod.vodRemarks,
                siteKey = vod.siteKey,
                siteName = vod.siteName,
                action = vod.action,
            )
        },
        page = page.coerceAtLeast(1),
        pageCount = pageCount.coerceAtLeast(1),
        savedAtMs = effectiveSavedAt,
    )

    private fun HomeSnapshotDto.toDomain(): HomeSnapshot = HomeSnapshot(
        configUrl = configUrl,
        siteKey = siteKey,
        classes = classes.map { it.toDomain() },
        filtersByClass = filtersByClass.mapValues { (_, list) -> list.map { it.toDomain() } },
        selectedClassId = selectedClassId,
        items = items.map { dto ->
            Vod(
                vodId = dto.vodId,
                vodName = dto.vodName,
                vodPic = dto.vodPic,
                vodRemarks = dto.vodRemarks,
                siteKey = dto.siteKey,
                siteName = dto.siteName,
                action = dto.action,
            )
        },
        page = page.coerceAtLeast(1),
        pageCount = pageCount.coerceAtLeast(1),
        savedAtMs = savedAtMs,
    )

    private fun VodClass.toDto(): VodClassDto = VodClassDto(
        typeId = typeId,
        typeName = typeName,
        filters = filters.map { it.toDto() },
    )

    private fun VodClassDto.toDomain(): VodClass = VodClass(
        typeId = typeId,
        typeName = typeName,
        filters = filters.map { it.toDomain() },
    )

    private fun VodFilter.toDto(): VodFilterDto = VodFilterDto(
        key = key,
        name = name,
        init = init,
        values = values.map { VodFilterValueDto(n = it.n, v = it.v) },
    )

    private fun VodFilterDto.toDomain(): VodFilter = VodFilter(
        key = key,
        name = name,
        init = init,
        values = values.map { VodFilterValue(n = it.n, v = it.v) },
    )
}
