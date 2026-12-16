package com.music.bitchord.data.innertube

internal suspend fun resumePrivateUpload(
    status: String?,
    received: Long?,
    fileSize: Long,
    sendRemaining: suspend (Long) -> Unit,
): Boolean {
    if (received == null || received !in 0L..fileSize) return false
    return when (status) {
        "active" -> {
            sendRemaining(received)
            true
        }
        "final" -> received == fileSize
        else -> false
    }
}
