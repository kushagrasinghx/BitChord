package com.music.wavr.desktop.services

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.security.MessageDigest

/** Ported from ytm-rs sponsorblock.rs: skips non-music sections (intros, sponsor reads, off-topic) of videos. Privacy-preserving hash-prefix lookup. */
class SponsorBlock {
    private val http = HttpClient.newHttpClient()
    private var videoId: String? = null
    private var segments: List<LongRange> = emptyList()

    fun load(id: String) {
        if (id == videoId) return
        videoId = id
        segments = runCatching {
            val full = MessageDigest.getInstance("SHA-256").digest(id.toByteArray()).joinToString("") { "%02x".format(it) }
            val cats = URLEncoder.encode("[\"music_offtopic\",\"sponsor\",\"intro\",\"outro\",\"selfpromo\"]", "UTF-8")
            val r = http.send(HttpRequest.newBuilder(URI("https://sponsor.ajay.app/api/skipSegments/${full.take(4)}?categories=$cats")).GET().build(), HttpResponse.BodyHandlers.ofString())
            if (r.statusCode() != 200) emptyList() else
                Json.parseToJsonElement(r.body()).jsonArray.filter { it.jsonObject["videoID"]?.jsonPrimitive?.content == id }.flatMap { v ->
                    v.jsonObject["segments"]!!.jsonArray.map {
                        val seg = it.jsonObject["segment"]!!.jsonArray
                        (seg[0].jsonPrimitive.content.toDouble() * 1000).toLong()..(seg[1].jsonPrimitive.content.toDouble() * 1000).toLong()
                    }
                }
        }.getOrDefault(emptyList())
    }

    /** Where to jump to if [positionMs] sits inside a segment, else null. */
    fun skipTarget(positionMs: Long): Long? = segments.firstOrNull { positionMs in it && it.last - positionMs > 500 }?.last
}
