package com.mewbox.tv.api.dlna

import com.mewbox.tv.bean.DlnaCastMedia
import com.mewbox.tv.bean.DlnaDevice
import com.mewbox.tv.bean.DlnaTransportState
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class DlnaControlClientTest {

    private lateinit var server: MockWebServer
    private lateinit var client: DlnaControlClient
    private lateinit var device: DlnaDevice

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        client = DlnaControlClient(OkHttpClient())
        val controlUrl = server.url("/upnp/control/AVTransport").toString()
        device = DlnaDevice(
            udn = "uuid:test-renderer",
            friendlyName = "测试电视",
            location = server.url("/desc.xml").toString(),
            host = server.hostName,
            controlUrl = controlUrl,
        )
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun cast_executesSetUriPlayAndSeekSequence() = runTest {
        server.enqueue(MockResponse().setResponseCode(200).setBody("<ok/>"))
        server.enqueue(MockResponse().setResponseCode(200).setBody("<ok/>"))
        server.enqueue(MockResponse().setResponseCode(200).setBody("<ok/>"))

        val result = client.cast(
            device,
            DlnaCastMedia(
                url = "https://cdn.example.com/video.mp4",
                title = "测试影片",
                positionMs = 65_000L,
            ),
        )
        assertTrue(result.isSuccess)
        assertEquals(3, server.requestCount)

        val setReq = server.takeRequest()
        assertEquals("\"urn:schemas-upnp-org:service:AVTransport:1#SetAVTransportURI\"", setReq.getHeader("SOAPACTION"))
        val setBody = setReq.body.readUtf8()
        assertTrue(setBody.contains("https://cdn.example.com/video.mp4"))
        assertTrue(setBody.contains("DIDL-Lite"))

        val playReq = server.takeRequest()
        assertEquals("\"urn:schemas-upnp-org:service:AVTransport:1#Play\"", playReq.getHeader("SOAPACTION"))

        val seekReq = server.takeRequest()
        assertEquals("\"urn:schemas-upnp-org:service:AVTransport:1#Seek\"", seekReq.getHeader("SOAPACTION"))
        assertTrue(seekReq.body.readUtf8().contains("<Target>00:01:05</Target>"))
    }

    @Test
    fun cast_retriesWithEmptyMetadataWhenDidlRejected() = runTest {
        server.enqueue(
            MockResponse().setResponseCode(500).setBody(
                "<s:Fault><detail><UPnPError><errorCode>402</errorCode></UPnPError></detail></s:Fault>",
            ),
        )
        server.enqueue(MockResponse().setResponseCode(200).setBody("<ok/>"))
        server.enqueue(MockResponse().setResponseCode(200).setBody("<ok/>"))

        val result = client.cast(
            device,
            DlnaCastMedia(
                url = "https://cdn.example.com/video.mp4",
                title = "测试影片",
                positionMs = 0L,
            ),
        )
        assertTrue(result.isSuccess)
        assertEquals(3, server.requestCount)

        val firstSet = server.takeRequest().body.readUtf8()
        assertTrue(firstSet.contains("DIDL-Lite"))
        val fallbackSet = server.takeRequest().body.readUtf8()
        assertFalse(fallbackSet.contains("DIDL-Lite"))
        assertTrue(fallbackSet.contains("<CurrentURIMetaData></CurrentURIMetaData>"))
        val playReq = server.takeRequest()
        assertEquals("\"urn:schemas-upnp-org:service:AVTransport:1#Play\"", playReq.getHeader("SOAPACTION"))
    }

    @Test
    fun cast_succeedsEvenIfPostPlaySeekFails() = runTest {
        server.enqueue(MockResponse().setResponseCode(200).setBody("<ok/>"))
        server.enqueue(MockResponse().setResponseCode(200).setBody("<ok/>"))
        server.enqueue(MockResponse().setResponseCode(500).setBody("<error/>"))

        val result = client.cast(
            device,
            DlnaCastMedia(
                url = "https://cdn.example.com/video.mp4",
                title = "测试影片",
                positionMs = 120_000L,
            ),
        )
        assertTrue(result.isSuccess)
        assertEquals(3, server.requestCount)
    }

    @Test
    fun pauseStopGetInfo_returnExpectedResults() = runTest {
        server.enqueue(MockResponse().setResponseCode(200).setBody("<ok/>"))
        server.enqueue(MockResponse().setResponseCode(200).setBody("<ok/>"))
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                "<u:GetPositionInfoResponse xmlns:u=\"urn:schemas-upnp-org:service:AVTransport:1\"><TrackDuration>00:45:00</TrackDuration><RelTime>00:05:10</RelTime></u:GetPositionInfoResponse>",
            ),
        )
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                "<u:GetTransportInfoResponse xmlns:u=\"urn:schemas-upnp-org:service:AVTransport:1\"><CurrentTransportState>PLAYING</CurrentTransportState></u:GetTransportInfoResponse>",
            ),
        )

        assertTrue(client.pause(device).isSuccess)
        assertTrue(client.stop(device).isSuccess)

        val posInfo = client.getPositionInfo(device).getOrThrow()
        assertEquals(310_000L, posInfo.positionMs)
        assertEquals(2_700_000L, posInfo.durationMs)

        val transport = client.getTransportInfo(device).getOrThrow()
        assertEquals(DlnaTransportState.PLAYING, transport)
    }
}
