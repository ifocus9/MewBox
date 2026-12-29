package com.mewbox.tv.api.dlna

import com.mewbox.tv.api.net.LanAddressResolver
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * DLNA 投屏地址校验与本机回环地址改写器：
 * Node.js 源代理常返回 `127.0.0.1` / `localhost` 播放链接，投屏至电视时需改写为手机局域网 IPv4。
 */
object DlnaUrlRewriter {

    sealed class CastUrlResult {
        data class Ready(val url: String) : CastUrlResult()
        data class Unsupported(val reason: String) : CastUrlResult()
    }

    private val LOOPBACK_HOSTS = setOf("127.0.0.1", "localhost", "0.0.0.0")

    fun resolveCastUrl(
        rawUrl: String,
        lanIpProvider: () -> String? = { LanAddressResolver.resolveLanIpv4() },
    ): CastUrlResult {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty()) {
            return CastUrlResult.Unsupported("暂无可投屏播放地址")
        }

        val parsed = trimmed.toHttpUrlOrNull()
            ?: return CastUrlResult.Unsupported("当前播放协议暂不支持 DLNA 投屏")

        if (parsed.host.lowercase() !in LOOPBACK_HOSTS) {
            return CastUrlResult.Ready(trimmed)
        }

        val lanIp = lanIpProvider()
            ?.trim()
            ?.takeIf { LanAddressResolver.parseIpv4Octets(it) != null }
            ?: return CastUrlResult.Unsupported("未检测到局域网连接，请确认手机已连接 Wi-Fi")

        val rewritten = parsed.newBuilder()
            .host(lanIp)
            .build()
            .toString()
        return CastUrlResult.Ready(rewritten)
    }
}
