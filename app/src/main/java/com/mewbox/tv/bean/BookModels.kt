package com.mewbox.tv.bean

import androidx.room.Entity
import androidx.room.PrimaryKey
import kotlinx.serialization.Serializable

/** 支持的本地书籍格式 */
enum class BookFormat(
    val storageValue: String,
    val extension: String,
    val label: String,
) {
    TXT("txt", "txt", "TXT"),
    EPUB("epub", "epub", "EPUB"),
    ;

    companion object {
        fun fromStorage(raw: String?): BookFormat? {
            val normalized = raw?.trim()?.lowercase()
            return entries.firstOrNull { it.storageValue == normalized }
        }

        fun fromFileName(fileName: String?): BookFormat? {
            val ext = fileName?.substringAfterLast('.', "")?.trim()?.lowercase() ?: return null
            return entries.firstOrNull { it.extension == ext }
        }
    }
}

/** 书架书籍实体与阅读进度记录 */
@Entity(tableName = "book")
data class BookEntity(
    @PrimaryKey val id: String,
    val title: String,
    val author: String = "",
    /** 对应 [BookFormat.storageValue] */
    val format: String,
    /** 应用私有目录内的书籍文件路径（files/books/<id>/source.<ext>） */
    val filePath: String,
    /** 封面本地路径（files/books/<id>/cover.jpg，空串表示无封面） */
    val coverPath: String = "",
    val chapterCount: Int = 0,
    val lastChapterIndex: Int = 0,
    /** 当前章内字符偏移，保证滚动/分页切换与重启后精准续读 */
    val lastCharOffset: Int = 0,
    val lastTtsSentenceIndex: Int = 0,
    val progress: Float = 0f,
    val fileSize: Long = 0L,
    val contentHash: String = "",
    val addedAt: Long = System.currentTimeMillis(),
    val lastReadAt: Long = System.currentTimeMillis(),
) {
    val bookFormat: BookFormat
        get() = BookFormat.fromStorage(format) ?: BookFormat.TXT
}

/** 章节索引项（落盘于 files/books/<id>/chapters.json） */
@Serializable
data class ChapterIndex(
    val index: Int,
    val title: String,
    /** TXT 字节起止偏移 */
    val startOffset: Long = 0L,
    val endOffset: Long = 0L,
    /** EPUB 内部 spine XHTML 路径 */
    val href: String = "",
    /** 目录层级（0 为顶层，1+ 为子章节缩进） */
    val level: Int = 0,
)

/** 章节正文内嵌图片段落标记 */
object ReaderImageToken {
    private const val PREFIX = "[[MEW_IMG:"
    private const val SUFFIX = "]]"

    fun encode(path: String): String = "$PREFIX$path$SUFFIX"

    fun isImage(paragraph: String): Boolean =
        paragraph.startsWith(PREFIX) &&
            paragraph.endsWith(SUFFIX) &&
            paragraph.length > PREFIX.length + SUFFIX.length

    fun decode(paragraph: String): String? =
        if (isImage(paragraph)) {
            paragraph.substring(PREFIX.length, paragraph.length - SUFFIX.length)
        } else {
            null
        }
}

/** 章节正文内容 */
data class ChapterContent(
    val chapterIndex: Int,
    val title: String,
    val paragraphs: List<String>,
)

/** 阅读翻页模式 */
enum class ReaderPageMode(
    val storageValue: String,
    val label: String,
) {
    Scroll("scroll", "上下滚动"),
    Paged("paged", "左右翻页"),
    ;

    companion object {
        fun fromStorage(raw: String?): ReaderPageMode {
            val normalized = raw?.trim()?.lowercase()
            return entries.firstOrNull { it.storageValue == normalized } ?: Scroll
        }
    }
}

/** 阅读器纸张配色主题 */
enum class ReaderPaperTheme(
    val storageValue: String,
    val label: String,
) {
    System("system", "跟随主题"),
    Sepia("sepia", "羊皮纸"),
    Green("green", "护眼绿"),
    Night("night", "深黑护眼"),
    ;

    companion object {
        fun fromStorage(raw: String?): ReaderPaperTheme {
            val normalized = raw?.trim()?.lowercase()
            return entries.firstOrNull { it.storageValue == normalized } ?: System
        }
    }
}

/** 语音听书引擎类型 */
enum class TtsEngineType(
    val storageValue: String,
    val label: String,
) {
    Edge("edge", "Edge 神经语音"),
    OpenAi("openai", "自定义 HTTP 语音"),
    System("system", "系统 TTS"),
    ;

    companion object {
        fun fromStorage(raw: String?): TtsEngineType {
            val normalized = raw?.trim()?.lowercase()
            return entries.firstOrNull { it.storageValue == normalized } ?: Edge
        }
    }
}

/** 内置微软 Edge 神经语音音色 */
data class EdgeVoice(
    val id: String,
    val label: String,
    val desc: String,
) {
    companion object {
        const val DEFAULT_NARRATOR_ID = "zh-CN-YunjianNeural"
        const val DEFAULT_DIALOG_ID = "zh-CN-XiaoxiaoNeural"

        val presets: List<EdgeVoice> = listOf(
            EdgeVoice("zh-CN-YunjianNeural", "云健", "沉稳播讲男声"),
            EdgeVoice("zh-CN-XiaoxiaoNeural", "晓晓", "温暖自然女声"),
            EdgeVoice("zh-CN-YunxiNeural", "云希", "阳光青年男声"),
            EdgeVoice("zh-CN-XiaoyiNeural", "晓伊", "灵动清新女声"),
            EdgeVoice("zh-CN-YunyangNeural", "云扬", "新闻播报男声"),
            EdgeVoice("zh-CN-liaoning-XiaobeiNeural", "晓北", "东北方言女声"),
            EdgeVoice("zh-CN-shaanxi-XiaoniNeural", "晓妮", "陕西方言女声"),
        )

        fun labelOf(id: String): String =
            presets.firstOrNull { it.id == id }?.label ?: id
    }
}

/** OpenAI /v1/audio/speech 兼容 HTTP 语音服务配置 */
@Serializable
data class OpenAiTtsConfig(
    val baseUrl: String = "",
    val apiKey: String = "",
    val model: String = "tts-1",
    val voice: String = "alloy",
) {
    val isConfigured: Boolean
        get() = baseUrl.isNotBlank() && voice.isNotBlank()
}

/** 书架展示形态 */
enum class BookshelfLayoutMode(
    val storageValue: String,
    val label: String,
) {
    Grid("grid", "封面网格"),
    List("list", "详情列表"),
    ;

    companion object {
        fun fromStorage(raw: String?): BookshelfLayoutMode {
            val normalized = raw?.trim()?.lowercase()
            return entries.firstOrNull { it.storageValue == normalized } ?: Grid
        }
    }
}

/** 书架阅读状态筛选 */
enum class BookshelfFilter(
    val label: String,
    val emptyHint: String,
) {
    All("全部", "暂无书籍"),
    Reading("在读", "暂无在读书籍"),
    Unread("未读", "暂无未读书籍"),
    Finished("已读", "暂无已读书籍"),
}

/** 阅读器与听书全局偏好设置 */
data class ReaderSettings(
    val fontSizeSp: Float = 19f,
    val lineHeightMultiplier: Float = 1.65f,
    val pageMode: ReaderPageMode = ReaderPageMode.Scroll,
    val paperTheme: ReaderPaperTheme = ReaderPaperTheme.System,
    val bookshelfLayout: BookshelfLayoutMode = BookshelfLayoutMode.Grid,
    val ttsEngine: TtsEngineType = TtsEngineType.Edge,
    val edgeNarratorVoice: String = EdgeVoice.DEFAULT_NARRATOR_ID,
    val edgeDialogVoiceEnabled: Boolean = false,
    val edgeDialogVoice: String = EdgeVoice.DEFAULT_DIALOG_ID,
    val systemTtsEnginePkg: String = "",
    val ttsRate: Float = 1.0f,
    val openAiConfig: OpenAiTtsConfig = OpenAiTtsConfig(),
)

/** 智能分句后的朗读单元 */
data class TtsSentence(
    val index: Int,
    val paragraphIndex: Int,
    val startInParagraph: Int,
    val endInParagraph: Int,
    val text: String,
    val isDialog: Boolean,
)

/** 听书播放状态 */
enum class TtsPlaybackStatus {
    Idle,
    Loading,
    Playing,
    Paused,
    Error,
}

/** 听书状态机对外暴露的不可变快照 */
data class TtsUiState(
    val status: TtsPlaybackStatus = TtsPlaybackStatus.Idle,
    val bookId: String = "",
    val bookTitle: String = "",
    val chapterIndex: Int = 0,
    val chapterTitle: String = "",
    val sentenceIndex: Int = -1,
    val currentSentence: TtsSentence? = null,
    val totalSentences: Int = 0,
    val rate: Float = 1.0f,
    val engineType: TtsEngineType = TtsEngineType.Edge,
    val errorMessage: String? = null,
) {
    val isActive: Boolean
        get() = status != TtsPlaybackStatus.Idle && bookId.isNotBlank()

    val isPreview: Boolean
        get() = bookId == PREVIEW_BOOK_ID

    val isPlayingOrLoading: Boolean
        get() = status == TtsPlaybackStatus.Playing || status == TtsPlaybackStatus.Loading

    companion object {
        const val PREVIEW_BOOK_ID = "__preview__"
    }
}
