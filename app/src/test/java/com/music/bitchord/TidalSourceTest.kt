package com.music.bitchord

import com.music.bitchord.data.sources.tidal.TidalClient
import com.music.bitchord.data.sources.tidal.TidalDash
import com.music.bitchord.data.sources.tidal.TidalDashStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

class TidalSourceTest {

    @Test
    fun `dash prepare resolves relative base url and segment template`() {
        val xml = """
            <MPD><Period><BaseURL>media/</BaseURL>
            <AdaptationSet contentType="audio"><Representation id="a" audioSamplingRate="96000">
            <SegmentTemplate initialization="init.mp4" media="seg-${'$'}Number${'$'}.m4s" />
            </Representation></AdaptationSet></Period></MPD>
        """.trimIndent()

        val prepared = TidalDash.prepare(xml, "https://api.tidal.com/v1/tracks/123/playbackinfopostpaywall")

        assertTrue(prepared.contains("<BaseURL>https://api.tidal.com/v1/tracks/123/media/</BaseURL>"))
        assertTrue(prepared.contains("initialization=\"https://api.tidal.com/v1/tracks/123/media/init.mp4\""))
        assertTrue(
            prepared.contains("media=\"https://api.tidal.com/v1/tracks/123/media/seg-${'$'}Number${'$'}.m4s\""),
        )
    }

    @Test
    fun `dash prepare keeps absolute cdn urls unchanged`() {
        val xml = """
            <MPD><Period><BaseURL>https://cdn.tidal.example/music/</BaseURL>
            <AdaptationSet contentType="audio"><Representation id="FLAC,96000,24" codecs="flac">
            <SegmentTemplate initialization="init.mp4" media="seg-${'$'}Number${'$'}.m4s" />
            </Representation></AdaptationSet></Period></MPD>
        """.trimIndent()

        val prepared = TidalDash.prepare(xml, null)

        assertTrue(prepared.contains("<BaseURL>https://cdn.tidal.example/music/</BaseURL>"))
        assertTrue(prepared.contains("initialization=\"https://cdn.tidal.example/music/init.mp4\""))
        assertTrue(
            prepared.contains("media=\"https://cdn.tidal.example/music/seg-${'$'}Number${'$'}.m4s\""),
        )
    }

    @Test
    fun `dash prepare keeps each representation on its own base url`() {
        val xml = """
            <MPD><Period><AdaptationSet contentType="audio">
            <Representation id="a" codecs="flac"><BaseURL>https://cdn.example/a/</BaseURL>
            <SegmentTemplate initialization="init.mp4" media="seg-${'$'}Number${'$'}.m4s"/></Representation>
            <Representation id="b" codecs="flac"><BaseURL>https://cdn.example/b/</BaseURL>
            <SegmentTemplate initialization="init.mp4" media="seg-${'$'}Number${'$'}.m4s"/></Representation>
            </AdaptationSet></Period></MPD>
        """.trimIndent()

        val prepared = TidalDash.prepare(xml, null)

        assertTrue(prepared.contains("media=\"https://cdn.example/a/seg-${'$'}Number${'$'}.m4s\""))
        assertTrue(prepared.contains("media=\"https://cdn.example/b/seg-${'$'}Number${'$'}.m4s\""))
    }

    @Test
    fun `dash analysis refuses protected manifests and picks best lossless representation`() {
        val protectedXml = """
            <MPD><Period><AdaptationSet contentType="audio">
            <ContentProtection value="cenc"/>
            <Representation id="a" codecs="flac" onDemand="true"/>
            </AdaptationSet></Period></MPD>
        """.trimIndent()
        val protectedAnalysis = TidalDash.analyze(protectedXml)
        assertNotNull(protectedAnalysis)
        assertTrue(protectedAnalysis!!.protected)
        assertNull(TidalDash.best(protectedAnalysis))

        val xml = """
            <MPD xmlns="urn:mpeg:dash:schema:mpd:2011"><Period><AdaptationSet contentType="audio" mimeType="audio/mp4">
            <Representation id="aac" codecs="mp4a.40.2" audioSamplingRate="44100" bandwidth="320000"/>
            <Representation id="FLAC,96000,24" codecs="flac" audioSamplingRate="96000" bandwidth="4608000"/>
            </AdaptationSet></Period></MPD>
        """.trimIndent()
        val analysis = TidalDash.analyze(xml)!!
        val best = TidalDash.best(analysis)
        assertNotNull(best)
        assertEquals(TidalDash.CodecKind.FLAC, best!!.codecKind)
        assertEquals(96000, best.sampleRate)
        assertEquals(24, best.bitDepth)
    }

    @Test
    fun `data uri manifest decodes base64 payload`() {
        val xml = "<MPD><Period/></MPD>"
        val uri = "data:application/dash+xml;base64," + Base64.getEncoder().encodeToString(xml.toByteArray())

        assertEquals(xml, TidalDash.decodeDataUri(uri))
        assertNull(TidalDash.decodeDataUri("https://example.com/manifest.mpd"))
    }

    @Test
    fun `dash store round trips manifests under its own scheme`() {
        val xml = "<MPD><Period/></MPD>"
        val url = TidalDashStore.put(xml)

        assertTrue(url.startsWith("tidal-dash://manifest/"))
        assertTrue(url.endsWith(".mpd"))
        assertTrue(TidalDashStore.isManifestUrl(url))
        assertEquals(xml, TidalDashStore.manifestText(url))
    }

    @Test
    fun `tidal search rows keep artwork quality and atmos markers`() {
        val body = """
            {"items":[
              {"id":1,"title":"Song","duration":245,"explicit":true,
               "audioQuality":"LOSSLESS","audioModes":["STEREO"],
               "artists":[{"name":"Artist A"},{"name":"Artist B"}],
               "album":{"title":"Album","cover":"01234567-89ab-cdef-0123-456789abcdef"}},
              {"id":2,"title":"Spatial","duration":200,
               "audioQuality":"LOW","audioModes":["DOLBY_ATMOS"],
               "artists":[{"name":"Artist C"}]}
            ]}
        """.trimIndent()

        val rows = TidalClient.parseSearchResponse(body)

        assertEquals(2, rows.size)
        assertEquals("Song", rows[0].title)
        assertEquals("Artist A, Artist B", rows[0].artist)
        assertEquals("Album", rows[0].album)
        assertEquals(245, rows[0].durationSec)
        assertEquals(
            "https://resources.tidal.com/images/01234567/89ab/cdef/0123/456789abcdef/640x640.jpg",
            rows[0].artworkUrl,
        )
        assertEquals(true, rows[0].isExplicit)
        assertTrue(rows[1].isDolbyAtmos)
        assertEquals("DOLBY_ATMOS", rows[1].audioQuality)
    }

    @Test
    fun `tidal playback response decodes a dash manifest into stream metadata`() {
        val xml = """
            <MPD><Period><AdaptationSet contentType="audio" mimeType="audio/mp4">
            <Representation id="FLAC,96000,24" codecs="flac" audioSamplingRate="96000" bandwidth="4608000">
            <BaseURL>https://cdn.tidal.example/hires/</BaseURL>
            <SegmentTemplate initialization="init.mp4" media="seg-${'$'}Number${'$'}.m4s"/>
            </Representation></AdaptationSet></Period></MPD>
        """.trimIndent()
        val encoded = Base64.getEncoder().encodeToString(xml.toByteArray())
        val body = """
            {"manifest":"$encoded","manifestMimeType":"application/dash+xml","audioQuality":"HI_RES_LOSSLESS"}
        """.trimIndent()

        val resolved = TidalClient.parsePlayback(
            body = body,
            step = "HI_RES_LOSSLESS",
            requestUrl = "https://api.tidal.com/v1/tracks/123/playbackinfopostpaywall",
        ).resolved

        assertNotNull(resolved)
        assertEquals("flac", resolved!!.format.codec)
        assertEquals(96000, resolved.format.sampleRateHz)
        assertEquals(24, resolved.format.bitDepth)
        assertEquals(null, resolved.format.kbps)
        assertNotNull(resolved.xml)
        assertTrue(resolved.xml!!.contains("media=\"https://cdn.tidal.example/hires/seg-${'$'}Number${'$'}.m4s\""))
    }

    @Test
    fun `tidal playback response accepts progressive json manifest`() {
        val inner = """{"urls":["https://cdn.tidal.example/track.flac"],"codecs":"flac"}"""
        val encoded = Base64.getEncoder().encodeToString(inner.toByteArray())
        val body = """{"manifest":"$encoded","manifestMimeType":"application/vnd.tidal.bts","audioQuality":"LOSSLESS"}"""

        val resolved = TidalClient.parsePlayback(
            body = body,
            step = "LOSSLESS",
            requestUrl = "https://api.tidal.com/v1/tracks/123/playbackinfopostpaywall",
        ).resolved

        assertNotNull(resolved)
        assertEquals("https://cdn.tidal.example/track.flac", resolved!!.url)
        assertEquals("flac", resolved.format.codec)
        assertEquals(16, resolved.format.bitDepth)
        assertEquals(null, resolved.xml)
    }
}
