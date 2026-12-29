package com.mewbox.tv.api.net

import timber.log.Timber
import java.net.Inet4Address
import java.net.NetworkInterface

/**
 * 本机局域网 IPv4 候选选举与首选网卡解析工具（供 T4 共享地址与 DLNA SSDP 绑定复用）。
 */
object LanAddressResolver {

    private val EXCLUDED_IFACE_PREFIXES = listOf("lo", "tun", "tap", "ppp", "rmnet", "ccmni", "dummy", "v4-")

    data class NetworkCandidate(
        val interfaceName: String,
        val ip: String,
        val isUp: Boolean = true,
        val isLoopback: Boolean = false,
    )

    data class PreferredInterface(
        val networkInterface: NetworkInterface,
        val address: Inet4Address,
    )

    fun parseIpv4Octets(ip: String): IntArray? {
        val parts = ip.split('.')
        if (parts.size != 4) return null
        val octets = IntArray(4)
        for (i in 0 until 4) {
            val part = parts[i]
            if (part.isEmpty() || (part.length > 1 && part[0] == '0')) return null
            val num = part.toIntOrNull() ?: return null
            if (num !in 0..255) return null
            octets[i] = num
        }
        return octets
    }

    fun selectPreferredLanIpv4(candidates: List<NetworkCandidate>): String? {
        var bestIp: String? = null
        var bestScore = Int.MIN_VALUE

        for (candidate in candidates) {
            val score = scoreIfEligible(candidate) ?: continue
            if (score > bestScore) {
                bestScore = score
                bestIp = candidate.ip.trim()
            }
        }
        return bestIp
    }

    fun resolveLanIpv4(): String? = resolvePreferredInterface()?.address?.hostAddress

    fun resolvePreferredLanIpv4Address(): Inet4Address? = resolvePreferredInterface()?.address

    fun resolvePreferredInterface(): PreferredInterface? = try {
        val interfaces = NetworkInterface.getNetworkInterfaces() ?: return null
        var best: PreferredInterface? = null
        var bestScore = Int.MIN_VALUE

        while (interfaces.hasMoreElements()) {
            val nif = interfaces.nextElement()
            val isUp = nif.isUp
            val isLoopback = nif.isLoopback
            val ifaceName = nif.name.orEmpty()
            val addresses = nif.inetAddresses
            while (addresses.hasMoreElements()) {
                val addr = addresses.nextElement()
                if (addr is Inet4Address) {
                    val ip = addr.hostAddress ?: continue
                    val score = scoreIfEligible(
                        NetworkCandidate(
                            interfaceName = ifaceName,
                            ip = ip,
                            isUp = isUp,
                            isLoopback = isLoopback,
                        ),
                    ) ?: continue
                    if (score > bestScore) {
                        bestScore = score
                        best = PreferredInterface(networkInterface = nif, address = addr)
                    }
                }
            }
        }
        best
    } catch (e: Exception) {
        Timber.w(e, "解析本机局域网网卡失败")
        null
    }

    private fun scoreIfEligible(candidate: NetworkCandidate): Int? {
        if (!candidate.isUp || candidate.isLoopback) return null
        val iface = candidate.interfaceName.trim().lowercase()
        if (EXCLUDED_IFACE_PREFIXES.any { iface.startsWith(it) }) return null

        val ip = candidate.ip.trim()
        val octets = parseIpv4Octets(ip) ?: return null
        if (isUnusableLanOctets(octets)) return null

        val privateRank = privateSegmentRank(octets)
        return scoreCandidate(iface, privateRank)
    }

    private fun isUnusableLanOctets(octets: IntArray): Boolean {
        if (octets[0] == 127 || octets[0] == 0) return true
        return octets[0] == 169 && octets[1] == 254
    }

    private fun privateSegmentRank(octets: IntArray): Int = when {
        octets[0] == 192 && octets[1] == 168 -> 3
        octets[0] == 10 -> 2
        octets[0] == 172 && octets[1] in 16..31 -> 1
        else -> 0
    }

    private fun scoreCandidate(iface: String, privateRank: Int): Int {
        val tier = when {
            privateRank > 0 && (iface.startsWith("wlan") || iface.startsWith("ap")) -> 3
            privateRank > 0 && iface.startsWith("eth") -> 2
            privateRank > 0 -> 1
            else -> 0
        }
        return tier * 10 + privateRank
    }
}
