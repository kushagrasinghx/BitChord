package com.music.bitchord.data.sources

import com.music.bitchord.auth.TidalAuth
import com.music.bitchord.data.TrackLog
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.sources.tidal.TidalClient
import com.music.bitchord.data.sources.tidal.TidalDashStore
import com.music.bitchord.data.sources.tidal.TidalSessionException
import com.music.bitchord.data.sources.tidal.TidalTrack
import com.music.bitchord.data.sources.tidal.TidalUnavailableException
import com.music.bitchord.playback.StreamContainer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Collections
import java.util.Locale

/**
 * First-party Tidal source backed by the listener's own Tidal account.
 *
 * The catalogue is searched through Tidal's v1 API and streams are resolved
 * directly in this process. Lossless and Hi-Res answers arrive as MPEG-DASH
 * manifests; their XML is kept in [TidalDashStore] and read by Media3 without
 * a local HTTP server. Progressive answers are used as delivered by Tidal.
 */
class TidalSource(
    override val config: SourceConfig,
) : MusicSource, SourceRegistry.ConfigBacked {

    override val configId: String get() = config.id
    override val kind: SourceKind get() = SourceKind.TIDAL
    override val displayName: String get() = config.label.ifBlank { SourceKind.TIDAL.label }

    private val rows = Collections.synchronizedMap(
        object : LinkedHashMap<String, TidalTrack>(32, 0.75f, true) {
            override fun removeEldestEntry(eldest: Map.Entry<String, TidalTrack>?): Boolean = size > MAX_ROWS
        },
    )

    override suspend fun health(): SourceHealth = withContext(Dispatchers.IO) {
        if (!TidalAuth.isSignedIn) {
            return@withContext SourceHealth.Rejected("Not signed in. Tap to sign in to Tidal.")
        }
        try {
            val session = TidalClient.verifySession()
            val details = listOfNotNull(
                "Signed in",
                session.countryCode.takeIf { it.isNotBlank() },
                "Hi-Res FLAC",
                "Dolby Atmos",
            ).joinToString(" · ")
            SourceHealth.Ok(details)
        } catch (e: CancellationException) {
            throw e
        } catch (e: TidalSessionException) {
            SourceHealth.Rejected(e.message ?: "Tidal sign-in expired. Sign in again.")
        } catch (e: TidalUnavailableException) {
            TrackLog.w(TAG, "Tidal health check failed: ${e.message}")
            SourceHealth.Unreachable(e.message ?: "Could not reach Tidal")
        } catch (e: Exception) {
            TrackLog.w(TAG, "Tidal health check failed: ${e.javaClass.simpleName}: ${e.message}")
            SourceHealth.Unreachable("Could not reach Tidal")
        }
    }

    override suspend fun search(
        query: String,
        limit: Int,
        waitForAll: Boolean,
        request: StreamRequest?,
        target: TrackMatcher.Target?,
    ): List<Song> = withContext(Dispatchers.IO) {
        if (query.isBlank() || limit <= 0 || !TidalAuth.isSignedIn) return@withContext emptyList()
        val found = try {
            TidalClient.search(query, limit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: TidalSessionException) {
            TrackLog.w(TAG, "Tidal search skipped: ${e.message}")
            return@withContext emptyList()
        } catch (e: Exception) {
            TrackLog.w(TAG, "Tidal search failed: ${e.message}")
            return@withContext emptyList()
        }
        found.asSequence()
            .filter { it.id.isNotBlank() && it.title.isNotBlank() }
            .take(limit)
            .map { track ->
                rows[track.id] = track
                track.toSong(config.id)
            }
            .toList()
    }

    override suspend fun stream(trackId: String, request: StreamRequest): SourceStream? =
        withContext(Dispatchers.IO) {
            if (trackId.isBlank() || !TidalAuth.isSignedIn) return@withContext null
            val lossless = request is StreamRequest.Lossless
            val resolved = try {
                TidalClient.resolveStream(
                    trackId = trackId,
                    lossless = lossless,
                    atmosWanted = DeviceCodecs.atmosWanted,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: TidalSessionException) {
                TrackLog.w(TAG, "Tidal stream skipped: ${e.message}")
                return@withContext null
            } catch (e: Exception) {
                TrackLog.w(TAG, "Tidal stream failed for $trackId: ${e.message}")
                return@withContext null
            } ?: return@withContext null

            val url = resolved.xml?.let { xml ->
                TidalDashStore.put(xml).also { StreamContainer.declare(it, "dash") }
            } ?: resolved.url?.takeIf { it.isNotBlank() } ?: return@withContext null

            val belowRequest = lossless &&
                resolved.format.isLossless != true &&
                !resolved.format.isDolbyAtmos
            if (belowRequest) {
                TrackLog.d(
                    TAG,
                    "Tidal offered ${resolved.format.summary} for $trackId; no lossless rendition was granted",
                )
            }
            if (resolved.format.isDolbyAtmos) {
                TrackLog.d(TAG, "Tidal stream for $trackId is Dolby Atmos (${resolved.format.summary})")
            }
            SourceStream(
                url = url,
                format = resolved.format,
                belowRequest = belowRequest,
                durationSec = rows[trackId]?.durationSec,
            )
        }

    /** Drops cached rows when this source is replaced or removed. */
    fun release() {
        rows.clear()
    }

    companion object {
        private const val TAG = "BitChord"
        private const val MAX_ROWS = 256

        internal fun TidalTrack.toSong(configId: String): Song {
            val quality = when {
                isDolbyAtmos -> ModuleSource.DOLBY
                audioQuality?.contains("LOSSLESS", ignoreCase = true) == true ||
                    audioQuality?.contains("HI_RES", ignoreCase = true) == true ||
                    isHiRes -> ModuleSource.LOSSLESS
                else -> null
            }
            return Song(
                videoId = SourceRegistry.trackKey(configId, id),
                title = title,
                artist = artist,
                albumName = album?.takeIf { it.isNotBlank() },
                thumbnailUrl = artworkUrl,
                durationText = durationSec?.takeIf { it > 0 }?.let { seconds ->
                    String.format(Locale.ROOT, "%d:%02d", seconds / 60, seconds % 60)
                },
                isExplicit = isExplicit,
                sourceQuality = quality,
                sourceHiRes = isHiRes && !isDolbyAtmos,
            )
        }
    }
}
