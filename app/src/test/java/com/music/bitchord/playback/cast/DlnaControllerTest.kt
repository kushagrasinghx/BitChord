package com.music.bitchord.playback.cast

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DlnaControllerTest {

    @Test
    fun `parseDeviceDescription extracts friendlyName and resolves AVTransport controlURL`() {
        val xml = """
            <root xmlns="urn:schemas-upnp-org:device-1-0">
              <device>
                <friendlyName>Living Room Speaker</friendlyName>
                <serviceList>
                  <service>
                    <serviceType>urn:schemas-upnp-org:service:AVTransport:1</serviceType>
                    <controlURL>/upnp/control/AVTransport1</controlURL>
                  </service>
                </serviceList>
              </device>
            </root>
        """.trimIndent()
        val dev = DlnaController.parseDeviceDescription("uuid:123", "http://192.168.1.40:1400/xml/device.xml", xml)
        assertNotNull(dev)
        assertEquals("Living Room Speaker", dev!!.friendlyName)
        assertEquals("http://192.168.1.40:1400/upnp/control/AVTransport1", dev.avTransportControlUrl)
    }

    @Test
    fun `parseHeader extracts LOCATION case-insensitively`() {
        val ssdp = "HTTP/1.1 200 OK\r\nlocation: http://192.168.1.10:8080/desc.xml\r\nUSN: uuid:abc\r\n\r\n"
        assertEquals("http://192.168.1.10:8080/desc.xml", DlnaController.parseHeader(ssdp, "LOCATION"))
        assertTrue(DlnaController.buildSoapEnvelope("<Play/>").contains("<Play/>"))
    }
}
