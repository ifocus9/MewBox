package com.mewbox.tv.reader.tts

import com.mewbox.tv.bean.ReaderSettings
import com.mewbox.tv.bean.TtsSentence
import java.io.File

/** 音频合成类 TTS 引擎契约（Edge-TTS / OpenAI 兼容 HTTP TTS 共用） */
interface AudioSynthesizingTtsEngine {
    suspend fun synthesize(
        sentence: TtsSentence,
        settings: ReaderSettings,
    ): Result<File>
}
