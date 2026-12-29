package com.mewbox.tv.engine.nodejs

import com.mewbox.tv.api.net.LanAddressResolver
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * Node.js 暴露的 T4 订阅入口地址构建与本机局域网 IPv4 解析工具。
 */
object NodeT4Endpoint {

    const val T4_CONFIG_PATH = "/t4/config"

    data class NetworkCandidate(
        val interfaceName: String,
        val ip: String,
        val isUp: Boolean = true,
        val isLoopback: Boolean = false,
    )

    fun buildLocalT4Url(baseAddress: String): String {
        val parsed = baseAddress.trim().toHttpUrlOrNull() ?: return ""
        val host = if (parsed.host.equals("localhost", ignoreCase = true)) "127.0.0.1" else parsed.host
        return parsed.newBuilder()
            .host(host)
            .encodedPath(T4_CONFIG_PATH)
            .query(null)
            .fragment(null)
            .build()
            .toString()
    }

    fun buildLanT4Url(baseAddress: String, lanIp: String?): String {
        val parsed = baseAddress.trim().toHttpUrlOrNull() ?: return ""
        val ip = lanIp?.trim()?.takeIf { LanAddressResolver.parseIpv4Octets(it) != null } ?: return ""
        return parsed.newBuilder()
            .host(ip)
            .encodedPath(T4_CONFIG_PATH)
            .query(null)
            .fragment(null)
            .build()
            .toString()
    }

    fun selectPreferredLanIpv4(candidates: List<NetworkCandidate>): String? =
        LanAddressResolver.selectPreferredLanIpv4(
            candidates.map {
                LanAddressResolver.NetworkCandidate(
                    interfaceName = it.interfaceName,
                    ip = it.ip,
                    isUp = it.isUp,
                    isLoopback = it.isLoopback,
                )
            },
        )

    fun resolveLanIpv4(): String? = LanAddressResolver.resolveLanIpv4()
}

