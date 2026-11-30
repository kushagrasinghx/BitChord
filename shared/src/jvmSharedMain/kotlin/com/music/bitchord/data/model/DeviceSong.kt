package com.music.bitchord.data.model

import com.music.bitchord.data.sources.SourceTrackKeys

/** Device, remote-file and downloaded source tracks retain the device's like store. */
fun Song.usesDeviceLikes(): Boolean = localUri != null &&
    (videoId.startsWith("content://") || videoId.startsWith("file://") ||
        videoId.startsWith("webdav:") || videoId.startsWith("smb:") ||
        SourceTrackKeys.parse(videoId) != null)
