package com.mewbox.tv.di

import com.mewbox.tv.reader.parser.BookParser
import com.mewbox.tv.reader.parser.EpubBookParser
import com.mewbox.tv.reader.parser.TxtBookParser
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoSet

/** 本地书籍解析引擎绑定（TXT / EPUB，二期可无缝扩展 MOBI） */
@Module
@InstallIn(SingletonComponent::class)
abstract class BookModule {
    @Binds @IntoSet
    abstract fun bindTxtParser(parser: TxtBookParser): BookParser

    @Binds @IntoSet
    abstract fun bindEpubParser(parser: EpubBookParser): BookParser
}
