package com.mewbox.tv.domain.dlna

import com.mewbox.tv.api.dlna.DlnaControlClient
import com.mewbox.tv.bean.DlnaCastMedia
import com.mewbox.tv.bean.DlnaDevice
import com.mewbox.tv.bean.DlnaTransportState
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class DlnaCastManagerTest {

    private class FakeKeepAlive : DlnaCastKeepAlive {
        var startedCount = 0
        var stoppedCount = 0

        override fun onCastStarted() {
            startedCount++
        }

        override fun onCastStopped() {
            stoppedCount++
        }
    }

    private lateinit var server: MockWebServer
    private lateinit var keepAlive: FakeKeepAlive
    private lateinit var manager: DlnaCastManager
    private lateinit var device: DlnaDevice

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        keepAlive = FakeKeepAlive()
        manager = DlnaCastManager(
            discoverDevices = { emptyFlow() },
            controlClient = DlnaControlClient(OkHttpClient()),
            keepAlive = keepAlive,
            lanIpProvider = { "192.168.50.10" },
        )
        device = DlnaDevice(
            udn = "uuid:tv-1",
            friendlyName = "客厅电视",
            location = server.url("/desc.xml").toString(),
            host = server.hostName,
            controlUrl = server.url("/upnp/control/AVTransport").toString(),
        )
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun cast_rewritesLoopbackStartsKeepAliveAndTracksRawUrl() = runTest {
        server.enqueue(MockResponse().setResponseCode(200).setBody("<ok/>"))
        server.enqueue(MockResponse().setResponseCode(200).setBody("<ok/>"))

        val rawUrl = "http://127.0.0.1:9988/proxy/video.m3u8?id=1"
        val res = manager.cast(
            device = device,
            media = DlnaCastMedia(
                url = rawUrl,
                title = "测试电影 - 第1集",
                positionMs = 0L,
            ),
        )
        assertTrue(res.isSuccess)
        assertEquals(1, keepAlive.startedCount)
        assertEquals(0, keepAlive.stoppedCount)

        val state = manager.state.value
        assertTrue(state.isCasting)
        assertEquals(device, state.activeDevice)
        assertEquals("http://192.168.50.10:9988/proxy/video.m3u8?id=1", state.activeMediaUrl)
        assertEquals(rawUrl, state.activeRawMediaUrl)
        assertEquals(DlnaTransportState.PLAYING, state.transportState)
    }

    @Test
    fun cast_failureDoesNotStartKeepAlive() = runTest {
        // 首次带 DIDL-Lite 失败 + 空元数据重试失败
        server.enqueue(MockResponse().setResponseCode(500).setBody("<err/>"))
        server.enqueue(MockResponse().setResponseCode(500).setBody("<err/>"))

        val res = manager.cast(
            device = device,
            media = DlnaCastMedia(
                url = "https://cdn.example.com/v.mp4",
                title = "失败测试",
            ),
        )
        assertTrue(res.isFailure)
        assertEquals(0, keepAlive.startedCount)
        assertFalse(manager.state.value.isCasting)
        assertNull(manager.state.value.activeDevice)
    }

    @Test
    fun toggleSeekAndStop_updateStateAndReleaseKeepAlive() = runTest {
        server.enqueue(MockResponse().setResponseCode(200).setBody("<ok/>")) // SetAVTransportURI
        server.enqueue(MockResponse().setResponseCode(200).setBody("<ok/>")) // Play
        server.enqueue(MockResponse().setResponseCode(200).setBody("<ok/>")) // Pause
        server.enqueue(MockResponse().setResponseCode(200).setBody("<ok/>")) // Seek
        server.enqueue(MockResponse().setResponseCode(200).setBody("<ok/>")) // Stop

        assertTrue(
            manager.cast(
                device = device,
                media = DlnaCastMedia(url = "https://cdn.example.com/v.mp4", title = "电影"),
            ).isSuccess,
        )

        assertTrue(manager.togglePlayPause().isSuccess)
        assertEquals(DlnaTransportState.PAUSED, manager.state.value.transportState)

        assertTrue(manager.seekTo(95_000L).isSuccess)
        assertEquals(95_000L, manager.state.value.remotePositionMs)

        val resumeMs = manager.stopCast()
        assertEquals(95_000L, resumeMs)
        assertEquals(1, keepAlive.stoppedCount)
        assertFalse(manager.state.value.isCasting)
        assertEquals("", manager.state.value.activeRawMediaUrl)
        assertEquals("", manager.state.value.activeMediaUrl)
    }
}
