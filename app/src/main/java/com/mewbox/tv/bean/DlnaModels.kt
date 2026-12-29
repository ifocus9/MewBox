package com.mewbox.tv.bean

const val DEFAULT_AV_TRANSPORT_SERVICE = "urn:schemas-upnp-org:service:AVTransport:1"

/**
 * 局域网内发现的可投屏 DLNA 媒体渲染器设备
 */
data class DlnaDevice(
    val udn: String,
    val friendlyName: String,
    val location: String,
    val host: String,
    val controlUrl: String,
    val serviceType: String = DEFAULT_AV_TRANSPORT_SERVICE,
    val manufacturer: String = "",
    val modelName: String = "",
)

/**
 * 待投屏媒体信息
 */
data class DlnaCastMedia(
    val url: String,
    val title: String,
    val headers: Map<String, String> = emptyMap(),
    val positionMs: Long = 0L,
)

/**
 * 远端 DLNA 播放传输状态
 */
enum class DlnaTransportState {
    IDLE,
    PLAYING,
    PAUSED,
    TRANSITIONING,
    STOPPED,
}

/**
 * 远端 DLNA 播放进度与总时长
 */
data class DlnaPositionInfo(
    val positionMs: Long,
    val durationMs: Long,
)
