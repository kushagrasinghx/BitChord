package com.music.bitchord.playback.cast

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URI
import java.net.URL

data class DlnaDevice(
    val usn: String,
    val friendlyName: String,
    val location: String,
    val avTransportControlUrl: String,
)

/**
 * Lightweight UPnP / DLNA MediaRenderer discovery (SSDP M-SEARCH) and
 * SOAP `AVTransport:1` control (SetAVTransportURI, Play, Pause, Stop, Seek).
 */
object DlnaController {
    private const val SSDP_ADDR = "239.255.255.250"
    private const val SSDP_PORT = 1900
    private const val MEDIA_RENDERER_ST = "urn:schemas-upnp-org:device:MediaRenderer:1"
    private const val AV_TRANSPORT_TYPE = "urn:schemas-upnp-org:service:AVTransport:1"

    suspend fun discoverDevices(timeoutMs: Int = 2_000): List<DlnaDevice> = withContext(Dispatchers.IO) {
        val searchMsg = buildString {
            append("M-SEARCH * HTTP/1.1\r\n")
            append("HOST: $SSDP_ADDR:$SSDP_PORT\r\n")
            append("MAN: \"ssdp:discover\"\r\n")
            append("MX: 2\r\n")
            append("ST: $MEDIA_RENDERER_ST\r\n\r\n")
        }.toByteArray(Charsets.US_ASCII)

        val locations = linkedMapOf<String, String>()
        DatagramSocket().use { socket ->
            socket.soTimeout = timeoutMs
            val packet = DatagramPacket(searchMsg, searchMsg.size, InetAddress.getByName(SSDP_ADDR), SSDP_PORT)
            socket.send(packet)

            val buf = ByteArray(4096)
            val deadline = System.currentTimeMillis() + timeoutMs
            while (System.currentTimeMillis() < deadline) {
                val resp = DatagramPacket(buf, buf.size)
                val received = runCatching { socket.receive(resp); true }.getOrDefault(false)
                if (!received) break
                val text = String(resp.data, 0, resp.length, Charsets.UTF_8)
                val loc = parseHeader(text, "LOCATION") ?: continue
                val usn = parseHeader(text, "USN") ?: loc
                locations[loc] = usn
            }
        }

        locations.mapNotNull { (loc, usn) ->
            runCatching {
                val xml = URL(loc).openStream().bufferedReader(Charsets.UTF_8).use { it.readText() }
                parseDeviceDescription(usn, loc, xml)
            }.getOrNull()
        }
    }

    internal fun parseHeader(ssdpText: String, headerName: String): String? {
        return ssdpText.lineSequence()
            .firstOrNull { it.startsWith("$headerName:", ignoreCase = true) }
            ?.substringAfter(":")
            ?.trim()
    }

    internal fun parseDeviceDescription(usn: String, location: String, xml: String): DlnaDevice? {
        val controlPath = extractControlUrl(xml) ?: return null
        val friendlyName = Regex("<friendlyName>([^<]+)</friendlyName>", RegexOption.IGNORE_CASE)
            .find(xml)?.groupValues?.get(1)?.trim() ?: "DLNA Renderer"
        val resolvedControl = URI(location).resolve(controlPath).toString()
        return DlnaDevice(
            usn = usn,
            friendlyName = friendlyName,
            location = location,
            avTransportControlUrl = resolvedControl,
        )
    }

    internal fun extractControlUrl(xml: String): String? {
        val serviceBlocks = Regex("<service>(.*?)</service>", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
            .findAll(xml)
        for (block in serviceBlocks) {
            val content = block.groupValues[1]
            if (content.contains(AV_TRANSPORT_TYPE, ignoreCase = true)) {
                return Regex("<controlURL>([^<]+)</controlURL>", RegexOption.IGNORE_CASE)
                    .find(content)?.groupValues?.get(1)?.trim()
            }
        }
        return null
    }

    suspend fun castTrack(device: DlnaDevice, streamUrl: String, title: String, artist: String): Boolean =
        withContext(Dispatchers.IO) {
            val didl = """
                <DIDL-Lite xmlns="urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/" xmlns:dc="http://purl.org/dc/elements/1.1/" xmlns:upnp="urn:schemas-upnp-org:metadata-1-0/upnp/">
                  <item id="0" parentID="-1" restricted="1">
                    <dc:title>${escapeXml(title)}</dc:title>
                    <dc:creator>${escapeXml(artist)}</dc:creator>
                    <upnp:class>object.item.audioItem.musicTrack</upnp:class>
                    <res protocolInfo="http-get:*:audio/*:*">${escapeXml(streamUrl)}</res>
                  </item>
                </DIDL-Lite>
            """.trimIndent()
            val setUriBody = """
                <u:SetAVTransportURI xmlns:u="$AV_TRANSPORT_TYPE">
                  <InstanceID>0</InstanceID>
                  <CurrentURI>${escapeXml(streamUrl)}</CurrentURI>
                  <CurrentURIMetaData>${escapeXml(didl)}</CurrentURIMetaData>
                </u:SetAVTransportURI>
            """.trimIndent()
            val setOk = sendSoap(device.avTransportControlUrl, "SetAVTransportURI", setUriBody)
            if (!setOk) return@withContext false
            play(device)
        }

    suspend fun play(device: DlnaDevice): Boolean = withContext(Dispatchers.IO) {
        sendSoap(device.avTransportControlUrl, "Play", """<u:Play xmlns:u="$AV_TRANSPORT_TYPE"><InstanceID>0</InstanceID><Speed>1</Speed></u:Play>""")
    }

    suspend fun pause(device: DlnaDevice): Boolean = withContext(Dispatchers.IO) {
        sendSoap(device.avTransportControlUrl, "Pause", """<u:Pause xmlns:u="$AV_TRANSPORT_TYPE"><InstanceID>0</InstanceID></u:Pause>""")
    }

    suspend fun stop(device: DlnaDevice): Boolean = withContext(Dispatchers.IO) {
        sendSoap(device.avTransportControlUrl, "Stop", """<u:Stop xmlns:u="$AV_TRANSPORT_TYPE"><InstanceID>0</InstanceID></u:Stop>""")
    }

    internal fun buildSoapEnvelope(innerBody: String): String = """
        <?xml version="1.0" encoding="utf-8"?>
        <s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/" s:encodingStyle="http://schemas.xmlsoap.org/soap/encoding/">
          <s:Body>$innerBody</s:Body>
        </s:Envelope>
    """.trimIndent()

    private fun sendSoap(controlUrl: String, action: String, innerBody: String): Boolean {
        return runCatching {
            val envelope = buildSoapEnvelope(innerBody)
            val conn = (URL(controlUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                connectTimeout = 5_000
                readTimeout = 8_000
                setRequestProperty("Content-Type", """text/xml; charset="utf-8"""")
                setRequestProperty("SOAPACTION", """"$AV_TRANSPORT_TYPE#$action"""")
            }
            conn.outputStream.use { it.write(envelope.toByteArray(Charsets.UTF_8)) }
            conn.responseCode in 200..299
        }.getOrDefault(false)
    }

    private fun escapeXml(s: String): String =
        s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")
}
