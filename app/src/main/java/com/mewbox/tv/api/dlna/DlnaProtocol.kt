package com.mewbox.tv.api.dlna

import com.mewbox.tv.bean.DEFAULT_AV_TRANSPORT_SERVICE
import com.mewbox.tv.bean.DlnaCastMedia
import com.mewbox.tv.bean.DlnaDevice
import com.mewbox.tv.bean.DlnaPositionInfo
import com.mewbox.tv.bean.DlnaTransportState
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.w3c.dom.Element
import org.w3c.dom.Node
import org.xml.sax.InputSource
import java.io.StringReader
import java.net.URI
import java.nio.charset.StandardCharsets
import java.util.Locale
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory

/**
 * 标准 UPnP / DLNA DMC 协议编解码器：
 * - SSDP M-SEARCH 报文构建与响应解析
 * - Device Description XML 解析（支持 URLBase、相对 controlURL、嵌套 deviceList）
 * - DIDL-Lite 元数据与 AVTransport 1.0 SOAP 1.1 请求/响应编解码
 */
object DlnaProtocol {

    const val SSDP_MULTICAST_HOST = "239.255.255.250"
    const val SSDP_PORT = 1900

    private const val AV_TRANSPORT_TYPE_PREFIX = "urn:schemas-upnp-org:service:AVTransport:"

    val SEARCH_TARGETS = listOf(
        "urn:schemas-upnp-org:device:MediaRenderer:1",
        DEFAULT_AV_TRANSPORT_SERVICE,
        "ssdp:all",
    )

    data class SsdpResponse(
        val location: String,
        val usn: String,
        val searchTarget: String,
        val server: String,
    )

    fun buildMSearchPacket(searchTarget: String, mxSeconds: Int = 2): ByteArray {
        val mx = mxSeconds.coerceIn(1, 5)
        val payload = buildString {
            append("M-SEARCH * HTTP/1.1\r\n")
            append("HOST: ").append(SSDP_MULTICAST_HOST).append(':').append(SSDP_PORT).append("\r\n")
            append("MAN: \"ssdp:discover\"\r\n")
            append("MX: ").append(mx).append("\r\n")
            append("ST: ").append(searchTarget).append("\r\n")
            append("\r\n")
        }
        return payload.toByteArray(StandardCharsets.UTF_8)
    }

    fun parseSsdpResponse(packetText: String): SsdpResponse? {
        if (packetText.isBlank()) return null
        val lines = packetText.split("\r\n", "\n")
        var location = ""
        var usn = ""
        var st = ""
        var server = ""

        for (rawLine in lines) {
            val colon = rawLine.indexOf(':')
            if (colon <= 0) continue
            val key = rawLine.substring(0, colon).trim().lowercase(Locale.ROOT)
            val value = rawLine.substring(colon + 1).trim()
            when (key) {
                "location" -> if (location.isEmpty()) location = value
                "usn" -> if (usn.isEmpty()) usn = value
                "st", "nt" -> if (st.isEmpty()) st = value
                "server" -> if (server.isEmpty()) server = value
            }
        }

        val parsedLocation = location.toHttpUrlOrNull() ?: return null
        return SsdpResponse(
            location = parsedLocation.toString(),
            usn = usn,
            searchTarget = st,
            server = server,
        )
    }

    fun parseDeviceDescription(location: String, xmlText: String): DlnaDevice? {
        val cleanXml = stripUtf8Bom(xmlText).trim()
        if (cleanXml.isEmpty()) return null
        val locationUrl = location.toHttpUrlOrNull() ?: return null

        val document = parseXmlDocument(cleanXml) ?: return null
        val root = document.documentElement ?: return null

        val urlBaseText = directChildText(root, "URLBase")?.trim().orEmpty()
        val baseUri = resolveBaseUri(location, urlBaseText)

        val deviceElements = collectElementsByLocalName(root, "device")
        for (deviceEl in deviceElements) {
            val serviceEl = findAvTransportService(deviceEl) ?: continue
            val serviceType = directChildText(serviceEl, "serviceType")
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?: DEFAULT_AV_TRANSPORT_SERVICE
            val rawControlUrl = directChildText(serviceEl, "controlURL")
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?: continue

            val resolvedControlUrl = resolveUrl(baseUri, rawControlUrl) ?: continue
            val udn = directChildText(deviceEl, "UDN")?.trim().orEmpty().ifBlank { location }
            val modelName = directChildText(deviceEl, "modelName")?.trim().orEmpty()
            val manufacturer = directChildText(deviceEl, "manufacturer")?.trim().orEmpty()
            val host = locationUrl.host
            val friendlyName = directChildText(deviceEl, "friendlyName")?.trim().orEmpty()
                .ifBlank { modelName }
                .ifBlank { host }

            return DlnaDevice(
                udn = udn,
                friendlyName = friendlyName,
                location = location,
                host = host,
                controlUrl = resolvedControlUrl,
                serviceType = serviceType,
                manufacturer = manufacturer,
                modelName = modelName,
            )
        }
        return null
    }

    fun escapeXml(value: String): String {
        if (value.isEmpty()) return ""
        val sb = StringBuilder(value.length + 16)
        for (ch in value) {
            when (ch) {
                '&' -> sb.append("&amp;")
                '<' -> sb.append("&lt;")
                '>' -> sb.append("&gt;")
                '\'' -> sb.append("&apos;")
                '"' -> sb.append("&quot;")
                else -> sb.append(ch)
            }
        }
        return sb.toString()
    }

    fun buildDidlLiteMetadata(media: DlnaCastMedia): String {
        val safeTitle = escapeXml(media.title.ifBlank { "MewBox" })
        val safeUrl = escapeXml(media.url)
        val headersJson = if (media.headers.isNotEmpty()) {
            escapeXml(Json.encodeToString(media.headers))
        } else {
            ""
        }
        return buildString {
            append("<DIDL-Lite xmlns=\"urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/\" ")
            append("xmlns:dc=\"http://purl.org/dc/elements/1.1/\" ")
            append("xmlns:upnp=\"urn:schemas-upnp-org:metadata-1-0/upnp/\">")
            append("<item id=\"0\" parentID=\"-1\" restricted=\"0\">")
            append("<dc:title>").append(safeTitle).append("</dc:title>")
            append("<dc:creator></dc:creator>")
            append("<upnp:class>object.item.videoItem</upnp:class>")
            if (headersJson.isNotEmpty()) {
                append("<dc:description>").append(headersJson).append("</dc:description>")
            }
            append("<res protocolInfo=\"http-get:*:video/*:*\">").append(safeUrl).append("</res>")
            append("</item>")
            append("</DIDL-Lite>")
        }
    }

    fun buildSoapEnvelope(
        serviceType: String,
        action: String,
        arguments: List<Pair<String, String>>,
    ): String {
        return buildString {
            append("<?xml version=\"1.0\" encoding=\"utf-8\"?>")
            append("<s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\" ")
            append("s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\">")
            append("<s:Body>")
            append("<u:").append(action).append(" xmlns:u=\"").append(escapeXml(serviceType)).append("\">")
            for ((name, rawValue) in arguments) {
                append('<').append(name).append('>')
                    .append(escapeXml(rawValue))
                    .append("</").append(name).append('>')
            }
            append("</u:").append(action).append('>')
            append("</s:Body>")
            append("</s:Envelope>")
        }
    }

    fun parsePositionInfoResponse(xmlText: String): DlnaPositionInfo? {
        val doc = parseXmlDocument(stripUtf8Bom(xmlText)) ?: return null
        val root = doc.documentElement ?: return null
        val relTimeText = findFirstElementText(root, "RelTime")
        val durationText = findFirstElementText(root, "TrackDuration")
        if (relTimeText == null && durationText == null) return null
        return DlnaPositionInfo(
            positionMs = parseDlnaTime(relTimeText),
            durationMs = parseDlnaTime(durationText),
        )
    }

    fun parseTransportStateResponse(xmlText: String): DlnaTransportState {
        val doc = parseXmlDocument(stripUtf8Bom(xmlText)) ?: return DlnaTransportState.IDLE
        val root = doc.documentElement ?: return DlnaTransportState.IDLE
        val raw = findFirstElementText(root, "CurrentTransportState")?.trim()?.uppercase(Locale.ROOT)
        return when (raw) {
            "PLAYING" -> DlnaTransportState.PLAYING
            "PAUSED_PLAYBACK", "PAUSED_RECORDING", "PAUSED" -> DlnaTransportState.PAUSED
            "TRANSITIONING" -> DlnaTransportState.TRANSITIONING
            "STOPPED" -> DlnaTransportState.STOPPED
            else -> DlnaTransportState.IDLE
        }
    }

    fun parseSoapFaultMessage(xmlText: String, httpCode: Int): String {
        val doc = parseXmlDocument(stripUtf8Bom(xmlText))
        val root = doc?.documentElement
        val errorCode = root?.let { findFirstElementText(it, "errorCode")?.trim()?.toIntOrNull() }
        val errorDesc = root?.let { findFirstElementText(it, "errorDescription")?.trim() }.orEmpty()
        val faultString = root?.let { findFirstElementText(it, "faultstring")?.trim() }.orEmpty()

        return when (errorCode) {
            402 -> "投屏参数无效，请重试"
            501 -> "设备拒绝执行该投屏操作"
            701 -> "当前设备状态不允许该操作"
            714 -> "电视端不支持当前媒体格式或地址"
            716 -> "电视端无法访问媒体资源"
            else -> errorDesc.ifBlank { faultString }.ifBlank { "投屏失败 (HTTP $httpCode)" }
        }
    }

    fun formatDlnaTime(ms: Long): String {
        if (ms <= 0L) return "00:00:00"
        val totalSeconds = ms / 1000L
        val hours = totalSeconds / 3600L
        val minutes = (totalSeconds % 3600L) / 60L
        val seconds = totalSeconds % 60L
        return String.format(Locale.US, "%02d:%02d:%02d", hours, minutes, seconds)
    }

    fun parseDlnaTime(raw: String?): Long {
        val text = raw?.trim().orEmpty()
        if (text.isEmpty() || text.equals("NOT_IMPLEMENTED", ignoreCase = true)) return 0L
        val clean = text.substringBefore('.')
        val parts = clean.split(':')
        if (parts.size != 3) return 0L
        val hours = parts[0].toLongOrNull() ?: return 0L
        val minutes = parts[1].toLongOrNull() ?: return 0L
        val seconds = parts[2].toLongOrNull() ?: return 0L
        if (hours < 0 || minutes !in 0..59 || seconds !in 0..59) return 0L
        return ((hours * 3600L) + (minutes * 60L) + seconds) * 1000L
    }

    private fun stripUtf8Bom(text: String): String =
        if (text.startsWith("\uFEFF")) text.substring(1) else text

    private fun parseXmlDocument(xmlText: String): org.w3c.dom.Document? {
        if (xmlText.isBlank()) return null
        return try {
            val factory = DocumentBuilderFactory.newInstance().apply {
                isNamespaceAware = true
                runCatching { setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true) }
                runCatching { setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
                runCatching { setFeature("http://xml.org/sax/features/external-general-entities", false) }
                runCatching { setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
                isExpandEntityReferences = false
            }
            factory.newDocumentBuilder().parse(InputSource(StringReader(xmlText)))
        } catch (_: Exception) {
            null
        }
    }

    private fun resolveBaseUri(location: String, urlBaseText: String): URI? {
        if (urlBaseText.isNotBlank() && urlBaseText.toHttpUrlOrNull() != null) {
            runCatching { URI(urlBaseText) }.getOrNull()?.let { return it }
        }
        return runCatching { URI(location) }.getOrNull()
    }

    private fun resolveUrl(baseUri: URI?, rawUrl: String): String? {
        rawUrl.toHttpUrlOrNull()?.let { return it.toString() }
        val base = baseUri ?: return null
        val resolved = runCatching {
            val normalized = if (rawUrl.startsWith("/")) rawUrl else "/$rawUrl"
            if (rawUrl.contains("://")) URI(rawUrl) else base.resolve(normalized)
        }.getOrNull() ?: return null
        return resolved.toString().toHttpUrlOrNull()?.toString()
    }

    private fun findAvTransportService(deviceElement: Element): Element? {
        val serviceList = directChildElements(deviceElement, "serviceList").firstOrNull() ?: return null
        for (serviceEl in directChildElements(serviceList, "service")) {
            val type = directChildText(serviceEl, "serviceType")?.trim().orEmpty()
            if (type.startsWith(AV_TRANSPORT_TYPE_PREFIX, ignoreCase = true)) {
                return serviceEl
            }
        }
        return null
    }

    private fun directChildElements(parent: Element, localName: String): List<Element> {
        val result = ArrayList<Element>()
        val children = parent.childNodes
        for (i in 0 until children.length) {
            val node = children.item(i)
            if (node.nodeType == Node.ELEMENT_NODE) {
                val el = node as Element
                val name = el.localName ?: el.tagName.substringAfter(':')
                if (name.equals(localName, ignoreCase = true)) {
                    result.add(el)
                }
            }
        }
        return result
    }

    private fun directChildText(parent: Element, localName: String): String? =
        directChildElements(parent, localName).firstOrNull()?.textContent

    private fun collectElementsByLocalName(root: Element, localName: String): List<Element> {
        val result = ArrayList<Element>()
        fun traverse(el: Element) {
            val name = el.localName ?: el.tagName.substringAfter(':')
            if (name.equals(localName, ignoreCase = true)) {
                result.add(el)
            }
            val children = el.childNodes
            for (i in 0 until children.length) {
                val child = children.item(i)
                if (child.nodeType == Node.ELEMENT_NODE) {
                    traverse(child as Element)
                }
            }
        }
        traverse(root)
        return result
    }

    private fun findFirstElementText(root: Element, localName: String): String? {
        val name = root.localName ?: root.tagName.substringAfter(':')
        if (name.equals(localName, ignoreCase = true)) {
            return root.textContent
        }
        val children = root.childNodes
        for (i in 0 until children.length) {
            val child = children.item(i)
            if (child.nodeType == Node.ELEMENT_NODE) {
                findFirstElementText(child as Element, localName)?.let { return it }
            }
        }
        return null
    }
}
