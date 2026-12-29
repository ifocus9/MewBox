package com.mewbox.tv.bean

import kotlinx.serialization.Serializable

/**
 * SMB 局域网连接配置。
 */
@Serializable
data class SmbConnectionConfig(
    val id: String,
    val name: String = "",
    val host: String,
    val port: Int = DEFAULT_PORT,
    val shareName: String = "",
    val domain: String = "",
    val username: String = "",
    val password: String = "",
    val isGuest: Boolean = false,
) {
    val displayName: String
        get() = name.trim().ifBlank { host.trim() }

    companion object {
        const val DEFAULT_PORT = 445
    }
}

/**
 * 某个 SMB 连接上次浏览的共享与目录位置。
 */
@Serializable
data class SmbLastLocation(
    val shareName: String,
    val path: String = "",
)

enum class SmbFileType {
    DIRECTORY,
    VIDEO,
    AUDIO,
    IMAGE,
    DOCUMENT,
    OTHER;

    companion object {
        private val VIDEO_EXTENSIONS = setOf(
            "mp4", "mkv", "ts", "m2ts", "mts", "mov", "avi",
            "flv", "webm", "rmvb", "rm", "wmv", "mpg", "mpeg",
            "m4v", "3gp", "vob", "asf", "f4v",
        )
        private val AUDIO_EXTENSIONS = setOf(
            "mp3", "flac", "aac", "wav", "ogg", "m4a", "opus", "ape", "alac", "wma",
        )
        private val IMAGE_EXTENSIONS = setOf(
            "jpg", "jpeg", "png", "webp", "gif", "bmp", "heic", "heif", "avif",
        )
        private val DOCUMENT_EXTENSIONS = setOf(
            "txt", "pdf", "epub", "mobi", "azw3", "doc", "docx",
            "xls", "xlsx", "ppt", "pptx", "srt", "ass", "ssa", "vtt", "lrc", "json", "xml",
            "md", "markdown", "yaml", "yml", "ini", "conf", "cfg", "properties", "toml", "csv", "log",
        )
        private val EDITABLE_TEXT_EXTENSIONS = setOf(
            "txt", "md", "markdown", "json", "xml", "yaml", "yml",
            "ini", "conf", "cfg", "properties", "toml", "csv", "tsv", "log",
            "srt", "ass", "ssa", "vtt", "lrc",
            "html", "htm", "css", "js", "ts", "sh", "bat", "ps1", "py", "sql", "env",
        )

        fun isEditableText(name: String, isDirectory: Boolean): Boolean {
            if (isDirectory) return false
            val ext = name.substringAfterLast('.', "").lowercase()
            return ext in EDITABLE_TEXT_EXTENSIONS
        }

        fun fromName(name: String, isDirectory: Boolean): SmbFileType {
            if (isDirectory) return DIRECTORY
            val ext = name.substringAfterLast('.', "").lowercase()
            return when (ext) {
                in VIDEO_EXTENSIONS -> VIDEO
                in AUDIO_EXTENSIONS -> AUDIO
                in IMAGE_EXTENSIONS -> IMAGE
                in DOCUMENT_EXTENSIONS -> DOCUMENT
                else -> OTHER
            }
        }
    }
}

data class SmbFileItem(
    val name: String,
    val path: String,
    val isDirectory: Boolean,
    val size: Long,
    val lastModifiedMs: Long,
    val fileType: SmbFileType = SmbFileType.fromName(name, isDirectory),
) {
    val isEditableText: Boolean
        get() = SmbFileType.isEditableText(name, isDirectory)
}

enum class SmbTransferDirection {
    DOWNLOAD,
    UPLOAD,
}

enum class SmbTransferStatus {
    RUNNING,
    COMPLETED,
    FAILED,
    CANCELLED,
}

data class SmbTransferTask(
    val id: String,
    val fileName: String,
    val direction: SmbTransferDirection,
    val transferredBytes: Long,
    val totalBytes: Long,
    val speedBytesPerSec: Long = 0L,
    val status: SmbTransferStatus = SmbTransferStatus.RUNNING,
    val errorMessage: String? = null,
    val savedLocationHint: String? = null,
)

data class SmbDiscoveredHost(
    val name: String,
    val host: String,
    val port: Int = SmbConnectionConfig.DEFAULT_PORT,
)

enum class SmbSortMode(val label: String) {
    NAME_ASC("按名称"),
    TIME_DESC("按修改时间"),
    SIZE_DESC("按大小"),
}
