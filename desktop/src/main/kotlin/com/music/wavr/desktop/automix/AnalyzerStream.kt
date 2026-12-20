package com.music.wavr.desktop.automix

/** A stream the analyser can decode: the URL, the headers its CDN expects, and how to read it. */
internal data class AnalyzerStream(
    val url: String,
    val headers: Map<String, String> = emptyMap(),
    /** Google's media servers answer 403 to a whole-file request and 206 to a window of it. */
    val windowedReads: Boolean = false,
    val sourceId: String? = null,
)

/** A file on this machine - a download or a local track - rather than anything streamed. */
internal val AnalyzerStream.isLocalFile: Boolean
    get() = !url.startsWith("http://", ignoreCase = true) && !url.startsWith("https://", ignoreCase = true)

internal fun AnalyzerStream.rangeCacheIdentity(trackId: String): String = "$trackId|$sourceId"

/** The PCM window an analysis pass works on. */
internal data class LoopRegion(val left: FloatArray, val right: FloatArray, val start: Double)
