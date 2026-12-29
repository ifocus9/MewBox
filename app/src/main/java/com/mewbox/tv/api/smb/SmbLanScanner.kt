package com.mewbox.tv.api.smb

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import com.mewbox.tv.bean.SmbDiscoveredHost
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import timber.log.Timber
import java.net.Inet4Address
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 基于 Android 原生 [NsdManager] 的局域网 SMB 设备扫描器（`_smb._tcp.`）。
 */
@Singleton
class SmbLanScanner @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    fun scanHosts(): Flow<List<SmbDiscoveredHost>> = callbackFlow {
        val nsdManager = context.getSystemService(Context.NSD_SERVICE) as? NsdManager
        if (nsdManager == null) {
            trySend(emptyList())
            close()
            return@callbackFlow
        }

        val discovered = ConcurrentHashMap<String, SmbDiscoveredHost>()
        val resolveExecutor = Executors.newSingleThreadExecutor()

        fun emitSnapshot() {
            trySend(discovered.values.sortedBy { it.name.lowercase() })
        }

        val serviceInfoCallback = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            object : NsdManager.ServiceInfoCallback {
                override fun onServiceInfoCallbackRegistrationFailed(errorCode: Int) {
                    Timber.w("SMB NSD 回调注册失败: $errorCode")
                }

                override fun onServiceUpdated(serviceInfo: NsdServiceInfo) {
                    val ipv4 = serviceInfo.hostAddresses
                        .filterIsInstance<Inet4Address>()
                        .firstOrNull { !it.isLoopbackAddress }
                        ?: serviceInfo.hostAddresses.firstOrNull { !it.isLoopbackAddress }
                    val hostAddr = ipv4?.hostAddress ?: return
                    val port = serviceInfo.port.takeIf { it > 0 } ?: 445
                    val name = serviceInfo.serviceName.ifBlank { hostAddr }
                    discovered[hostAddr] = SmbDiscoveredHost(name = name, host = hostAddr, port = port)
                    emitSnapshot()
                }

                override fun onServiceLost() = Unit

                override fun onServiceInfoCallbackUnregistered() = Unit
            }
        } else {
            null
        }

        val discoveryListener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(regType: String) {
                Timber.d("开始局域网 SMB 扫描: $regType")
            }

            override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && serviceInfoCallback != null) {
                    runCatching {
                        nsdManager.registerServiceInfoCallback(serviceInfo, resolveExecutor, serviceInfoCallback)
                    }.onFailure {
                        Timber.w(it, "注册 SMB 服务解析回调失败: ${serviceInfo.serviceName}")
                    }
                } else {
                    @Suppress("DEPRECATION")
                    nsdManager.resolveService(
                        serviceInfo,
                        object : NsdManager.ResolveListener {
                            override fun onResolveFailed(info: NsdServiceInfo, errorCode: Int) {
                                Timber.d("解析 SMB 服务失败: ${info.serviceName}, code=$errorCode")
                            }

                            override fun onServiceResolved(info: NsdServiceInfo) {
                                val hostAddr = info.host?.hostAddress ?: return
                                val port = info.port.takeIf { it > 0 } ?: 445
                                val name = info.serviceName.ifBlank { hostAddr }
                                discovered[hostAddr] = SmbDiscoveredHost(name = name, host = hostAddr, port = port)
                                emitSnapshot()
                            }
                        },
                    )
                }
            }

            override fun onServiceLost(serviceInfo: NsdServiceInfo) = Unit

            override fun onDiscoveryStopped(serviceType: String) {
                Timber.d("停止局域网 SMB 扫描: $serviceType")
            }

            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                Timber.w("启动局域网 SMB 扫描失败: $errorCode")
                close()
            }

            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {
                Timber.w("停止局域网 SMB 扫描失败: $errorCode")
            }
        }

        try {
            nsdManager.discoverServices(SMB_SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, discoveryListener)
        } catch (e: Exception) {
            Timber.w(e, "启动 SMB mDNS 扫描异常")
            close(e)
            return@callbackFlow
        }

        awaitClose {
            runCatching { nsdManager.stopServiceDiscovery(discoveryListener) }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && serviceInfoCallback != null) {
                runCatching { nsdManager.unregisterServiceInfoCallback(serviceInfoCallback) }
            }
            resolveExecutor.shutdownNow()
        }
    }

    companion object {
        private const val SMB_SERVICE_TYPE = "_smb._tcp."
    }
}
