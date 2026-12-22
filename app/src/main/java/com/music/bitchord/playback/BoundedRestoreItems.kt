package com.music.bitchord.playback

import androidx.media3.common.MediaItem
import com.music.bitchord.data.model.QueueTier
import com.music.bitchord.data.model.Song
import java.util.UUID

/**
 * One physical row of a bounded CONTEXT queue.
 *
 * A freshly materialised row gets its own `window:` entry id. A row rebuilt
 * from a persisted snapshot must instead keep the id the snapshot stored for
 * it, because [BoundedContextPersistence.savePlaybackState] only accepts
 * progress for the id written beside that snapshot.
 */
internal fun boundedMediaItem(
    song: Song,
    canonicalIndex: Int,
    cycleId: Long,
    entryId: String? = null,
): MediaItem {
    val entry = song.copy(
        queueTier = QueueTier.CONTEXT,
        queueEntryId = entryId ?: "window:${UUID.randomUUID()}",
    )
    return QueueShuffle.withQueueMetadata(
        entry.toMediaItem(),
        newEntryId = entry.queueEntryId,
        newCanonicalIndex = canonicalIndex,
        newTier = QueueTier.CONTEXT,
        newContextCycleId = cycleId,
    )
}

/**
 * Physical rows for a restored bounded queue.
 *
 * Reuses the entry ids [BoundedContextPersistence.restoreProjection] carried
 * over from the snapshot so the restored current row keeps matching the
 * progress scalar; minting new ids here makes every later position update
 * fail the id check and the next cold start resumes at the stale position.
 */
internal fun restoredBoundedItems(
    entries: List<BoundedContextPersistence.Entry>,
    window: QueueWindow,
): List<MediaItem> = entries.map { entry ->
    val canonicalIndex = entry.canonicalIndex
    if (canonicalIndex == null) {
        entry.song.toMediaItem()
    } else {
        boundedMediaItem(
            entry.song.copy(queueTier = QueueTier.CONTEXT),
            canonicalIndex,
            entry.cycleId ?: window.cycleId,
            entryId = entry.song.queueEntryId,
        )
    }
}
