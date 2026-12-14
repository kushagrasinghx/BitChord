package com.music.bitchord.download

/**
 * Why a yt-dlp download failed, kept apart from the text it failed with.
 *
 * The downloader has one job after a failure — decide whether another client
 * or format expression is worth trying — and the caller has another: say
 * something a listener can act on. Neither is well served by matching on a
 * whole traceback, so the traceback is classified once here and the two
 * decisions read the result.
 */
internal enum class YtDlpFailureKind {
    /** No format matched the selector: the video has no audio yt-dlp can hand over. */
    FORMAT,

    /** The request never reached YouTube, or was cut off on the way. */
    NETWORK,

    /** The stream started but never finished, usually a missing HLS segment. */
    INCOMPLETE,

    /** YouTube answered, but refused this video or this client. */
    EXTRACTOR,

    /** YouTube wants a signed-in session before it will serve this video. */
    SIGN_IN,

    /** The bytes arrived, but FFmpeg could not turn them into MP3. */
    FFMPEG,

    /** yt-dlp reported success but left no usable MP3 behind. */
    OUTPUT,

    /** yt-dlp or FFmpeg could not be started at all. */
    INIT,
}

/**
 * A yt-dlp failure already classified, with a message written for the listener.
 *
 * [rawOutput] keeps yt-dlp's own output. The user-facing [message] is a
 * sentence; the raw output is evidence, and salvage needs it to tell a run
 * that reached post-processing from one that stopped early.
 */
internal class YtDlpFailure(
    val kind: YtDlpFailureKind,
    message: String,
    cause: Throwable? = null,
    val rawOutput: String = message,
) : Exception(message, cause)

/**
 * The kind of failure [message] describes.
 *
 * Order matters: yt-dlp's format error ends in "not available", which would
 * otherwise read as an extractor refusal, and a failed FFmpeg post-process
 * quotes the extractor's own output above it. The most specific marker wins.
 */
internal fun classifyYtDlpFailure(message: String): YtDlpFailureKind {
    val text = message.lowercase()
    return when {
        "login_required" in text ||
            "sign in to confirm" in text ||
            "please sign in" in text ||
            "confirm you're not a bot" in text ||
            "confirm you are not a bot" in text ||
            "not a bot" in text ||
            "cookies are no longer valid" in text -> YtDlpFailureKind.SIGN_IN

        "requested format is not available" in text ||
            "no video formats found" in text ||
            "no formats found" in text ||
            "format is not available" in text ||
            "only images are available" in text -> YtDlpFailureKind.FORMAT

        "ffmpeg" in text ||
            "postprocessing" in text ||
            "post-processing" in text ||
            "conversion failed" in text ||
            "could not convert" in text ||
            "audio conversion" in text -> YtDlpFailureKind.FFMPEG

        "did not get any data blocks" in text ||
            "fragment not found" in text ||
            "skipping fragment" in text ||
            "incomplete read" in text ||
            "connection reset" in text ||
            "stream ended" in text -> YtDlpFailureKind.INCOMPLETE

        "unable to download" in text ||
            "http error" in text ||
            "timed out" in text ||
            "timeout" in text ||
            "connection" in text ||
            "network" in text ||
            "temporary failure" in text ||
            "ssl" in text ||
            "certificate" in text -> YtDlpFailureKind.NETWORK

        else -> YtDlpFailureKind.EXTRACTOR
    }
}

/** The `[youtube] id:` tag yt-dlp puts in front of its own sentence. */
private val YT_DLP_TAG = Regex("""^\[[^]]+]\s+(?:\S+:\s+)?""")

/** The last useful line of a yt-dlp traceback, without the log level or extractor tag. */
internal fun ytDlpDetail(message: String): String? {
    val lines = message.lineSequence()
        .map { it.trim() }
        .filter { it.isNotBlank() && !it.startsWith("WARNING") && !it.startsWith("Traceback") }
        .toList()
    // Prefer the actual error over whatever progress lines follow it. A run
    // that continues after a missing fragment ends with `[ExtractAudio]`, and
    // that is not the reason anything went wrong.
    val error = lines.lastOrNull { it.startsWith("ERROR: ", ignoreCase = true) }
        ?.removePrefix("ERROR: ")
        ?.removePrefix("error: ")
        ?.replaceFirst(YT_DLP_TAG, "")
    if (!error.isNullOrBlank()) return error
    return lines.lastOrNull()?.replaceFirst(YT_DLP_TAG, "")
}

/** A short, actionable sentence for [kind]; extractor failures keep YouTube's own words. */
internal fun YtDlpFailureKind.userMessage(detail: String?): String = when (this) {
    YtDlpFailureKind.FORMAT -> "This video has no downloadable audio"
    YtDlpFailureKind.NETWORK -> "Couldn't reach YouTube — check your connection"
    YtDlpFailureKind.INCOMPLETE -> "The audio stream broke off before it finished — try again"
    YtDlpFailureKind.EXTRACTOR -> detail?.takeIf { it.isNotBlank() } ?: "YouTube could not provide this video"
    YtDlpFailureKind.SIGN_IN -> "YouTube asked for a sign-in before sending this audio"
    YtDlpFailureKind.FFMPEG -> "The audio could not be converted to MP3"
    YtDlpFailureKind.OUTPUT -> "The download finished without an audio file"
    YtDlpFailureKind.INIT -> "The downloader could not start"
}
