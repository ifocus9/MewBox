package com.mewbox.tv.bean

/** 应用运行模式偏好：影音模式 / 阅读模式 */
enum class AppMode(
    val storageValue: String,
    val label: String,
) {
    Video("video", "影音模式"),
    Reader("reader", "阅读模式"),
    ;

    companion object {
        fun fromStorage(raw: String?): AppMode {
            val normalized = raw?.trim()?.lowercase()
            return entries.firstOrNull { it.storageValue == normalized } ?: Video
        }
    }
}
