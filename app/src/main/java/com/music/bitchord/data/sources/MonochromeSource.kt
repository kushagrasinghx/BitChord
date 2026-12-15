package com.music.bitchord.data.sources

import com.music.bitchord.data.Http
import com.music.bitchord.data.TrackLog
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.sources.addon.AddonQualityOption
import com.music.bitchord.data.sources.monochrome.MonochromeClient
import com.music.bitchord.data.sources.monochrome.MonochromeException
import com.music.bitchord.data.sources.monochrome.MonochromeSession
import com.music.bitchord.data.sources.monochrome.MonochromeStream
import com.music.bitchord.data.sources.monochrome.MonochromeTrack
import com.music.bitchord.playback.StreamContainer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Collections
import java.util.Locale

/**
 * A [MusicSource] talking directly to a Monochrome / `hifi-api` backend (or a
 * Monochrome `instances.json` mirror list).
 *
 * Serves 16-bit FLAC (`application/vnd.tidal.bts`) directly over HTTPS and
 * 24-bit Hi-Res FLAC (`application/dash+xml`) via [Http.LocalManifests] +
 * [StreamContainer.declare], so Media3 playback and [OfflineDash] /
 * [ManifestFile] downloads work without external middleware.
 */
class MonochromeSource(
    override val config: SourceConfig,
    private val client: MonochromeClient = MonochromeClient(config.baseUrl),
) : MusicSource, SourceRegistry.ConfigBacked {

    override val configId: String get() = config.id
    override val kind: SourceKind get() = config.kind
    override val displayName: String get() = config.displayName

    private val rows = Collections.synchronizedMap(
        object : LinkedHashMap<String, MonochromeTrack>(64, 0.75f, true) {
            override fun removeEldestEntry(eldest: Map.Entry<String, MonochromeTrack>) = size > MAX_ROWS
        },
    )

    override suspend fun health(): SourceHealth = withContext(Dispatchers.IO) {
        if (config.baseUrl.isBlank()) {
            return@withContext SourceHealth.Rejected("A Monochrome URL is required")
        }
        client.health().fold(
            onSuccess = { detail -> SourceHealth.Ok(detail) },
            onFailure = { failure ->
                val reason = failure.message ?: "Could not reach Monochrome"
                if (failure is MonochromeException) {
                    SourceHealth.Rejected(reason)
                } else {
                    TrackLog.w(TAG, "monochrome unreachable for ${config.displayName}: $reason")
                    SourceHealth.Unreachable(reason)
                }
            },
        )
    }

    override suspend fun search(
        query: String,
        limit: Int,
        waitForAll: Boolean,
        request: StreamRequest?,
        target: TrackMatcher.Target?,
    ): List<Song> = withContext(Dispatchers.IO) {
        if (query.isBlank()) return@withContext emptyList()
        if (shouldSkipForPlayback(isPlaybackSubstitution = request != null)) return@withContext emptyList()
        val tracks = client.search(query).getOrElse { failure ->
            TrackLog.w(TAG, "${config.displayName}: search failed — ${failure.message}")
            return@withContext emptyList()
        }
        val effectiveLimit = if (target != null) maxOf(limit, MATCH_SEARCH_LIMIT) else limit
        tracks.asSequence()
            .filter { it.id.isNotBlank() && it.title.isNotBlank() }
            .take(effectiveLimit)
            .map { track ->
                rows[track.id] = track
                Song(
                    videoId = SourceRegistry.trackKey(config.id, track.id),
                    title = track.title,
                    artist = track.artist,
                    albumName = track.album.ifBlank { null },
                    thumbnailUrl = track.artworkUrl,
                    durationText = track.durationSec?.let {
                        "${it / 60}:${"%02d".format(Locale.ROOT, it % 60)}"
                    },
                    sourceQuality = if (track.isDolbyAtmos) {
                        ModuleSource.DOLBY
                    } else {
                        ModuleSource.qualityTier(track.audioQuality)
                    },
                    sourceHiRes = !track.isDolbyAtmos && track.isHiRes,
                )
            }
            .toList()
    }

    override suspend fun stream(trackId: String, request: StreamRequest): SourceStream? =
        withContext(Dispatchers.IO) {
            if (shouldSkipForPlayback(isPlaybackSubstitution = true)) return@withContext null
            val quality = requestedQuality(request)
            val answer = client.track(trackId, quality).getOrElse { failure ->
                TrackLog.w(TAG, "${config.displayName}: stream failed for $trackId — ${failure.message}")
                return@withContext null
            }

            val statedKbps = (answer as? MonochromeStream.Direct)?.bitrateKbps
            val kbps = statedKbps ?: when (answer.audioQuality.uppercase(Locale.ROOT)) {
                MonochromeClient.QUALITY_HIGH -> 320
                MonochromeClient.QUALITY_LOW -> 96
                else -> when (quality) {
                    MonochromeClient.QUALITY_HIGH -> 320
                    MonochromeClient.QUALITY_LOW -> 96
                    else -> null
                }
            }
            val format = StreamFormat(
                codec = answer.codec,
                kbps = kbps,
                sampleRateHz = answer.sampleRateHz,
                bitDepth = answer.bitDepth,
                kbpsInferred = statedKbps == null && kbps != null,
            )

            if (ModuleSource.unplayable(format, atmosAllowed = DeviceCodecs.atmosWanted)) {
                val why = DeviceCodecs.atmosRefusal()
                TrackLog.w(
                    TAG,
                    "${config.displayName}: answered $quality with ${format.summary}, $why — passing",
                )
                return@withContext null
            }

            val url = when (answer) {
                is MonochromeStream.Direct -> {
                    if (ModuleSource.malformed(answer.url)) {
                        TrackLog.w(
                            TAG,
                            "${config.displayName}: malformed URL for $trackId; skipping it — ${answer.url.take(120)}",
                        )
                        return@withContext null
                    }
                    answer.url
                }
                is MonochromeStream.DashMpd -> {
                    val mpdUrl = Http.LocalManifests.putDashMpd("${config.id}_${trackId}_$quality", answer.mpdXml)
                    StreamContainer.declare(mpdUrl, "dash")
                    mpdUrl
                }
            }

            val streamHeaders = (answer as? MonochromeStream.Direct)?.headers.orEmpty()
            SourceStream(
                url = url,
                headers = streamHeaders,
                format = format,
                durationSec = rows[trackId]?.durationSec,
            )
        }

    private fun shouldSkipForPlayback(isPlaybackSubstitution: Boolean): Boolean {
        if (!client.isTracksApi) return false
        if (client.isCoolingDown()) return true
        return isPlaybackSubstitution &&
            MonochromeSession.needsVerification.value &&
            MonochromeSession.currentSession() == null
    }

    private fun requestedQuality(request: StreamRequest): String = when (request) {
        is StreamRequest.Lossless -> config.activeQuality?.value ?: MonochromeClient.QUALITY_HI_RES
        is StreamRequest.Best -> MonochromeClient.QUALITY_HIGH
        is StreamRequest.Capped ->
            if (request.maxKbps <= ModuleSource.LOW_CEILING_KBPS) MonochromeClient.QUALITY_LOW
            else MonochromeClient.QUALITY_HIGH
    }

    fun release() {
        rows.clear()
        client.clear()
    }

    fun clearCompletedTrackCalls() {
        client.clearCompletedTrackCalls()
    }

    companion object {
        private const val TAG = "BitChord"
        private const val MAX_ROWS = 256
        private const val MATCH_SEARCH_LIMIT = 40

        val DEFAULT_QUALITY_OPTIONS: List<AddonQualityOption> = listOf(
            AddonQualityOption(MonochromeClient.QUALITY_HI_RES, "Hi-Res FLAC (up to 24-bit/192 kHz)"),
            AddonQualityOption(MonochromeClient.QUALITY_LOSSLESS, "Lossless FLAC (16-bit/44.1 kHz)"),
            AddonQualityOption(MonochromeClient.QUALITY_HIGH, "High (320 kbps AAC)"),
        )

        val MONOCHROME_ST_QUALITY_OPTIONS: List<AddonQualityOption> = listOf(
            AddonQualityOption(MonochromeClient.QUALITY_LOSSLESS, "Lossless (FLAC)"),
            AddonQualityOption(MonochromeClient.QUALITY_HIGH, "High (320 kbps)"),
        )
    }
}
