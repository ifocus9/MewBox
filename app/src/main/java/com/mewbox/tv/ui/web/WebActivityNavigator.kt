package com.mewbox.tv.ui.web

import android.content.Context
import com.mewbox.tv.api.net.InternalWebNavigator
import com.mewbox.tv.bean.WebOptions
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Inject
import javax.inject.Singleton

/**
 * [InternalWebNavigator] 的 UI 层实现，负责拉起 [WebActivity]。
 */
@Singleton
class WebActivityNavigator @Inject constructor(
    @ApplicationContext private val context: Context,
) : InternalWebNavigator {
    override fun open(options: WebOptions) {
        WebActivity.open(context, options)
    }
}

@Module
@InstallIn(SingletonComponent::class)
abstract class WebNavigatorModule {
    @Binds
    @Singleton
    abstract fun bindInternalWebNavigator(impl: WebActivityNavigator): InternalWebNavigator
}
