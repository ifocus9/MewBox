package com.mewbox.tv.api.dlna

import com.mewbox.tv.bean.DlnaCastMedia
import com.mewbox.tv.bean.DlnaTransportState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.charset.StandardCharsets

class DlnaProtocolTest {

    @Test
    fun buildMSearchPacket_containsRequiredSsdpHeaders() {
        val packet = String(
            DlnaProtocol.buildMSearchPacket("urn:schemas-upnp-org:device:MediaRenderer:1", mxSeconds = 2),
            StandardCharsets.UTF_8,
        )
        assertTrue(packet.startsWith("M-SEARCH * HTTP/1.1\r\n"))
        assertTrue(packet.contains("HOST: 239.255.255.250:1900\r\n"))
        assertTrue(packet.contains("MAN: \"ssdp:discover\"\r\n"))
        assertTrue(packet.contains("MX: 2\r\n"))
        assertTrue(packet.contains("ST: urn:schemas-upnp-org:device:MediaRenderer:1\r\n"))
        assertTrue(packet.endsWith("\r\n\r\n"))
    }

    @Test
    fun parseSsdpResponse_caseInsensitiveHeadersAndRejectsInvalidLocation() {
        val raw = """
            HTTP/1.1 200 OK
            CACHE-CONTROL: max-age=1800
            location: http://192.168.1.88:49152/description.xml
            ST: urn:schemas-upnp-org:device:MediaRenderer:1
            USN: uuid:1234-5678::urn:schemas-upnp-org:device:MediaRenderer:1
            SERVER: Linux/5.4 UPnP/1.0 Cling/2.0
        """.trimIndent()
        val parsed = DlnaProtocol.parseSsdpResponse(raw)
        assertNotNull(parsed)
        assertEquals("http://192.168.1.88:49152/description.xml", parsed?.location)
        assertEquals("urn:schemas-upnp-org:device:MediaRenderer:1", parsed?.searchTarget)

        val noLocation = "HTTP/1.1 200 OK\r\nST: ssdp:all\r\n"
        assertNull(DlnaProtocol.parseSsdpResponse(noLocation))

        val nonHttpLocation = "HTTP/1.1 200 OK\r\nLOCATION: ftp://192.168.1.88/desc.xml\r\n"
        assertNull(DlnaProtocol.parseSsdpResponse(nonHttpLocation))
    }

    @Test
    fun parseDeviceDescription_resolvesUrlBaseAndRelativeControlUrlAndBom() {
        val xml = "\uFEFF" + """
            <?xml version="1.0" encoding="utf-8"?>
            <root xmlns="urn:schemas-upnp-org:device-1-0">
              <URLBase>http://192.168.1.88:49152</URLBase>
              <device>
                <deviceType>urn:schemas-upnp-org:device:MediaRenderer:1</deviceType>
                <friendlyName>客厅电视</friendlyName>
                <manufacturer>Sony</manufacturer>
                <modelName>BRAVIA 4K</modelName>
                <UDN>uuid:sony-tv-001</UDN>
                <serviceList>
                  <service>
                    <serviceType>urn:schemas-upnp-org:service:RenderingControl:1</serviceType>
                    <controlURL>/upnp/control/RenderingControl</controlURL>
                  </service>
                  <service>
                    <serviceType>urn:schemas-upnp-org:service:AVTransport:1</serviceType>
                    <controlURL>upnp/control/AVTransport</controlURL>
                  </service>
                </serviceList>
              </device>
            </root>
        """.trimIndent()

        val device = DlnaProtocol.parseDeviceDescription("http://192.168.1.88:49152/desc.xml", xml)
        assertNotNull(device)
        assertEquals("uuid:sony-tv-001", device?.udn)
        assertEquals("客厅电视", device?.friendlyName)
        assertEquals("192.168.1.88", device?.host)
        assertEquals("http://192.168.1.88:49152/upnp/control/AVTransport", device?.controlUrl)
        assertEquals("urn:schemas-upnp-org:service:AVTransport:1", device?.serviceType)
        assertEquals("Sony", device?.manufacturer)
        assertEquals("BRAVIA 4K", device?.modelName)
    }

    @Test
    fun parseDeviceDescription_supportsNestedDeviceListAndFiltersNonRenderer() {
        val nestedXml = """
            <root xmlns="urn:schemas-upnp-org:device-1-0">
              <device>
                <deviceType>urn:schemas-upnp-org:device:Basic:1</deviceType>
                <friendlyName>Gateway</friendlyName>
                <UDN>uuid:gw</UDN>
                <deviceList>
                  <device>
                    <deviceType>urn:schemas-upnp-org:device:MediaRenderer:1</deviceType>
                    <friendlyName>卧室投影仪</friendlyName>
                    <UDN>uuid:proj-2</UDN>
                    <serviceList>
                      <service>
                        <serviceType>urn:schemas-upnp-org:service:AVTransport:2</serviceType>
                        <controlURL>/AVTransport/control</controlURL>
                      </service>
                    </serviceList>
                  </device>
                </deviceList>
              </device>
            </root>
        """.trimIndent()

        val device = DlnaProtocol.parseDeviceDescription("http://192.168.31.60:8200/rootDesc.xml", nestedXml)
        assertNotNull(device)
        assertEquals("卧室投影仪", device?.friendlyName)
        assertEquals("http://192.168.31.60:8200/AVTransport/control", device?.controlUrl)
        assertEquals("urn:schemas-upnp-org:service:AVTransport:2", device?.serviceType)

        val nonRendererXml = """
            <root xmlns="urn:schemas-upnp-org:device-1-0">
              <device>
                <deviceType>urn:schemas-upnp-org:device:InternetGatewayDevice:1</deviceType>
                <friendlyName>Router</friendlyName>
                <UDN>uuid:router</UDN>
                <serviceList>
                  <service>
                    <serviceType>urn:schemas-upnp-org:service:WANIPConnection:1</serviceType>
                    <controlURL>/ctl/IPConn</controlURL>
                  </service>
                </serviceList>
              </device>
            </root>
        """.trimIndent()
        assertNull(DlnaProtocol.parseDeviceDescription("http://192.168.1.1:1900/igd.xml", nonRendererXml))
    }

    @Test
    fun buildDidlLiteAndSoapEnvelope_performsProperXmlEscaping() {
        val media = DlnaCastMedia(
            url = "http://192.168.1.2:9988/proxy?a=1&b=2",
            title = "测试<电影>&\"1\"",
            headers = mapOf("Referer" to "https://example.com/?x=1&y=2"),
        )
        val didl = DlnaProtocol.buildDidlLiteMetadata(media)
        assertTrue(didl.contains("<dc:title>测试&lt;电影&gt;&amp;&quot;1&quot;</dc:title>"))
        assertTrue(didl.contains("http://192.168.1.2:9988/proxy?a=1&amp;b=2"))
        assertTrue(didl.contains("<dc:description>"))

        val envelope = DlnaProtocol.buildSoapEnvelope(
            serviceType = "urn:schemas-upnp-org:service:AVTransport:1",
            action = "SetAVTransportURI",
            arguments = listOf(
                "InstanceID" to "0",
                "CurrentURI" to media.url,
                "CurrentURIMetaData" to didl,
            ),
        )
        // CurrentURIMetaData 中的 DIDL-Lite 必须完成双重转义
        assertTrue(envelope.contains("&lt;DIDL-Lite"))
        assertTrue(envelope.contains("&amp;amp;"))
    }

    @Test
    fun parsePositionAndTransportAndFault_parsesValidSoapResponses() {
        val posXml = """
            <s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/">
              <s:Body>
                <u:GetPositionInfoResponse xmlns:u="urn:schemas-upnp-org:service:AVTransport:1">
                  <TrackDuration>01:23:45.500</TrackDuration>
                  <RelTime>00:12:34</RelTime>
                </u:GetPositionInfoResponse>
              </s:Body>
            </s:Envelope>
        """.trimIndent()
        val posInfo = DlnaProtocol.parsePositionInfoResponse(posXml)
        assertNotNull(posInfo)
        assertEquals(754_000L, posInfo?.positionMs)
        assertEquals(5_025_000L, posInfo?.durationMs)

        val stateXml = """
            <s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/">
              <s:Body>
                <u:GetTransportInfoResponse xmlns:u="urn:schemas-upnp-org:service:AVTransport:1">
                  <CurrentTransportState>PAUSED_PLAYBACK</CurrentTransportState>
                </u:GetTransportInfoResponse>
              </s:Body>
            </s:Envelope>
        """.trimIndent()
        assertEquals(DlnaTransportState.PAUSED, DlnaProtocol.parseTransportStateResponse(stateXml))

        val faultXml = """
            <s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/">
              <s:Body>
                <s:Fault>
                  <detail>
                    <UPnPError xmlns="urn:schemas-upnp-org:control-1-0">
                      <errorCode>716</errorCode>
                      <errorDescription>Resource not found</errorDescription>
                    </UPnPError>
                  </detail>
                </s:Fault>
              </s:Body>
            </s:Envelope>
        """.trimIndent()
        assertEquals("电视端无法访问媒体资源", DlnaProtocol.parseSoapFaultMessage(faultXml, 500))
    }

    @Test
    fun formatAndParseDlnaTime_roundTripAndEdgeCases() {
        assertEquals("00:00:00", DlnaProtocol.formatDlnaTime(0L))
        assertEquals("00:00:00", DlnaProtocol.formatDlnaTime(-100L))
        assertEquals("01:02:03", DlnaProtocol.formatDlnaTime(3_723_000L))
        assertEquals(3_723_000L, DlnaProtocol.parseDlnaTime("1:02:03"))
        assertEquals(0L, DlnaProtocol.parseDlnaTime("NOT_IMPLEMENTED"))
        assertEquals(0L, DlnaProtocol.parseDlnaTime(null))
    }

    @Test
    fun urlRewriter_rewritesLoopbackToLanIpAndRejectsUnsupportedSchemes() {
        val rewritten = DlnaUrlRewriter.resolveCastUrl(
            rawUrl = "http://127.0.0.1:9988/proxy/play?id=123#frag",
            lanIpProvider = { "192.168.10.25" },
        )
        assertEquals(
            DlnaUrlRewriter.CastUrlResult.Ready("http://192.168.10.25:9988/proxy/play?id=123#frag"),
            rewritten,
        )

        val localhostRewritten = DlnaUrlRewriter.resolveCastUrl(
            rawUrl = "http://localhost:8080/live.m3u8",
            lanIpProvider = { "10.0.0.5" },
        )
        assertEquals(
            DlnaUrlRewriter.CastUrlResult.Ready("http://10.0.0.5:8080/live.m3u8"),
            localhostRewritten,
        )

        val publicUrl = DlnaUrlRewriter.resolveCastUrl(
            rawUrl = "https://cdn.example.com/movie.mp4",
            lanIpProvider = { null },
        )
        assertEquals(
            DlnaUrlRewriter.CastUrlResult.Ready("https://cdn.example.com/movie.mp4"),
            publicUrl,
        )

        val noWifi = DlnaUrlRewriter.resolveCastUrl(
            rawUrl = "http://127.0.0.1:9988/stream.mp4",
            lanIpProvider = { null },
        )
        assertTrue(noWifi is DlnaUrlRewriter.CastUrlResult.Unsupported)

        val smb = DlnaUrlRewriter.resolveCastUrl(
            rawUrl = "mewbox-smb://conn/share/movie.mkv",
            lanIpProvider = { "192.168.1.2" },
        )
        assertTrue(smb is DlnaUrlRewriter.CastUrlResult.Unsupported)

        val blank = DlnaUrlRewriter.resolveCastUrl("   ") { "192.168.1.2" }
        assertTrue(blank is DlnaUrlRewriter.CastUrlResult.Unsupported)
    }
}
