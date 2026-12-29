package com.mewbox.tv.api.net

import com.mewbox.tv.bean.WebOptions

/**
 * 内部 Webview 跳转端口：由底层（api / domain）依赖，UI 层提供具体实现并经 Hilt 绑定，避免反向依赖。
 */
interface InternalWebNavigator {
    fun open(options: WebOptions)

    object NoOp : InternalWebNavigator {
        override fun open(options: WebOptions) = Unit
    }
}
