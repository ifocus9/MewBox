package com.mewbox.tv.api.dlna

import android.content.Context
import android.net.wifi.WifiManager
import com.mewbox.tv.api.net.LanAddressResolver
import com.mewbox.tv.bean.DlnaDevice
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import timber.log.Timber
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.SocketTimeoutException
import java.nio.charset.StandardCharsets
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Named
import javax.inject.Singleton

/**
 * 局域网 DLNA 设备 SSDP 组播发现客户端：
 * 在独立 IO 协程中发送两轮 M-SEARCH 探测，并发拉取设备描述 XML 实时流式发射可用的 MediaRenderer 设备。
 */
@Singleton
class DlnaDiscoveryClient @Inject constructor(
    @ApplicationContext private val context: Context,
    @Named("dlna") private val client: OkHttpClient,
) {
    fun discoverDevices(scanWindowMs: Long = DEFAULT_SCAN_WINDOW_MS): Flow<DlnaDevice> = channelFlow {
        val multicastLock = acquireMulticastLock()
        val socket = createBoundSocket()
        if (socket == null) {
            releaseMulticastLock(multicastLock)
            return@channelFlow
        }

        val seenLocations = ConcurrentHashMap.newKeySet<String>()
        val seenUdns = ConcurrentHashMap.newKeySet<String>()

        try {
            val multicastAddress = InetAddress.getByName(DlnaProtocol.SSDP_MULTICAST_HOST)
            val senderJob = launch(Dispatchers.IO) {
                sendSearchBurst(socket, multicastAddress)
                delay(SECOND_SEARCH_DELAY_MS)
                if (isActive) {
                    sendSearchBurst(socket, multicastAddress)
                }
            }

            val deadlineMs = System.currentTimeMillis() + scanWindowMs.coerceAtLeast(1_500L)
            val buffer = ByteArray(RECV_BUFFER_BYTES)

            while (isActive && System.currentTimeMillis() < deadlineMs) {
                val packet = DatagramPacket(buffer, buffer.size)
                try {
                    socket.receive(packet)
                } catch (_: SocketTimeoutException) {
                    continue
                } catch (e: Exception) {
                    if (isActive) Timber.d(e, "SSDP 接收报文异常")
                    break
                }

                val text = String(packet.data, packet.offset, packet.length, StandardCharsets.UTF_8)
                val response = DlnaProtocol.parseSsdpResponse(text) ?: continue
                if (!seenLocations.add(response.location)) continue

                launch(Dispatchers.IO) {
                    val device = fetchDeviceDescription(response.location) ?: return@launch
                    if (seenUdns.add(device.udn)) {
                        trySend(device)
                    }
                }
            }

            senderJob.cancel()
        } catch (e: Exception) {
            Timber.w(e, "DLNA SSDP 设备扫描异常")
        } finally {
            runCatching { socket.close() }
            releaseMulticastLock(multicastLock)
        }
    }.flowOn(Dispatchers.IO)

    private fun createBoundSocket(): DatagramSocket? = try {
        val localIp = LanAddressResolver.resolvePreferredLanIpv4Address()
        DatagramSocket(null).apply {
            reuseAddress = true
            soTimeout = SOCKET_SO_TIMEOUT_MS
            if (localIp != null) {
                bind(InetSocketAddress(localIp, 0))
            } else {
                bind(InetSocketAddress(0))
            }
        }
    } catch (e: Exception) {
        Timber.w(e, "创建 SSDP DatagramSocket 失败")
        null
    }

    private fun sendSearchBurst(socket: DatagramSocket, multicastAddress: InetAddress) {
        for (target in DlnaProtocol.SEARCH_TARGETS) {
            try {
                val payload = DlnaProtocol.buildMSearchPacket(target, mxSeconds = 2)
                val packet = DatagramPacket(payload, payload.size, multicastAddress, DlnaProtocol.SSDP_PORT)
                socket.send(packet)
            } catch (e: Exception) {
                Timber.d(e, "发送 SSDP M-SEARCH 失败: target=%s", target)
            }
        }
    }

    private fun fetchDeviceDescription(location: String): DlnaDevice? {
        return try {
            val request = Request.Builder().url(location).get().build()
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return null
                val xml = response.body.string()
                DlnaProtocol.parseDeviceDescription(location, xml)
            }
        } catch (e: Exception) {
            Timber.d(e, "拉取 DLNA 设备描述失败: %s", location)
            null
        }
    }

    private fun acquireMulticastLock(): WifiManager.MulticastLock? = try {
        val wifiManager = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        wifiManager?.createMulticastLock("mewbox_dlna_cast")?.apply {
            setReferenceCounted(false)
            acquire()
        }
    } catch (e: Exception) {
        Timber.d(e, "获取 WifiManager MulticastLock 失败")
        null
    }

    private fun releaseMulticastLock(lock: WifiManager.MulticastLock?) {
        try {
            if (lock?.isHeld == true) {
                lock.release()
            }
        } catch (e: Exception) {
            Timber.d(e, "释放 WifiManager MulticastLock 失败")
        }
    }

    private companion object {
        private const val DEFAULT_SCAN_WINDOW_MS = 10_000L
        private const val SECOND_SEARCH_DELAY_MS = 900L
        private const val SOCKET_SO_TIMEOUT_MS = 500
        private const val RECV_BUFFER_BYTES = 4096
    }
}
