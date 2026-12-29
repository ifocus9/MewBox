package com.mewbox.tv.domain.dlna

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * DLNA 投屏前台保活契约（解耦单元测试与 Android Service 启动逻辑）
 */
interface DlnaCastKeepAlive {
    fun onCastStarted()
    fun onCastStopped()
}

@Singleton
class AndroidDlnaCastKeepAlive @Inject constructor(
    @ApplicationContext private val context: Context,
) : DlnaCastKeepAlive {
    override fun onCastStarted() {
        DlnaCastService.ensureStarted(context)
    }

    override fun onCastStopped() {
        DlnaCastService.ensureStopped(context)
    }
}
