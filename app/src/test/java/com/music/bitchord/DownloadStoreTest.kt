package com.music.bitchord

import com.music.bitchord.data.model.Song
import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.data.settings.AudioQuality
import com.music.bitchord.data.settings.DownloadQuality
import com.music.bitchord.data.sources.SourceResolver
import com.music.bitchord.data.sources.StreamRequest
import com.music.bitchord.download.DownloadStore
import com.music.bitchord.download.Downloader
import com.music.bitchord.download.Downloads
import com.music.bitchord.download.SavedSongMetadata
import com.music.bitchord.download.artistsCompatible
import com.music.bitchord.download.mediaStoreAssignedDifferentName
import com.music.bitchord.download.normalizeIdentityText
import com.music.bitchord.download.normalizeRelativePath
import com.music.bitchord.download.resolvedDownloadDates
import com.music.bitchord.download.selectMatchingMediaStoreRowId
import com.music.bitchord.download.youtubeDownloadBadge
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.text.Normalizer

/**
 * The decisions a download makes before a byte is fetched: what the file is
 * called, whether Android will keep one of it at all, what quality goes into it,
 * and whether the connection in hand is allowed to fetch it.
 *
 * The first two are worth pinning because both fail late and badly. A wrong
 * extension or MIME type is not a compile error and not a bad-sounding download
 * — it is `IllegalArgumentException: Unsupported MIME type` from inside a
 * `ContentResolver.insert`, several frames from anything naming the track, which
 * is precisely how every download in a build once failed while reporting itself
 * as a connection problem.
 *
 * The last two are worth pinning because they fail silently instead. A download
 * capped by the wrong setting is a file that plays perfectly and is not what was
 * asked for, and nothing about it looks wrong from outside.
 */
class DownloadStoreTest {

    private fun song(title: String, artist: String, videoId: String = "abc123") =
        Song(videoId = videoId, title = title, artist = artist, thumbnailUrl = null)

    @Test
    fun `old download metadata remains readable without an added date`() {
        val old = Json.decodeFromString<SavedSongMetadata>(
            """{"videoId":"abc","title":"Song","artist":"Artist","uri":"file:///song.webm"}""",
        )

        assertNull(old.dateAddedSeconds)
    }

    @Test
    fun `existing downloads use file time when no creation time was recorded`() {
        val (added, modified) = resolvedDownloadDates(
            persistedAddedSeconds = null,
            fileModifiedMillis = 1_725_000_123_999,
        )

        assertEquals(1_725_000_123L, added)
        assertEquals(1_725_000_123L, modified)
    }

    @Test
    fun `persisted creation time survives later file modifications`() {
        val (added, modified) = resolvedDownloadDates(
            persistedAddedSeconds = 1_700_000_000,
            fileModifiedMillis = 1_725_000_123_999,
        )

        assertEquals(1_700_000_000L, added)
        assertEquals(1_725_000_123L, modified)
    }

    // ---- What Android will store -------------------------------------------

    @Test
    fun `flac and wav map to the types the media store actually accepts`() {
        val flac = DownloadStore.storable("flac")
        assertEquals("flac", flac?.extension)
        assertEquals("audio/flac", flac?.mimeType)

        // Not audio/x-wav's mirror image: the x- prefix is on the MIME type
        // here and not on the extension.
        val wav = DownloadStore.storable("wav")
        assertEquals("wav", wav?.extension)
        assertEquals("audio/x-wav", wav?.mimeType)
    }

    @Test
    fun `alac is filed as the mp4 it actually is`() {
        val alac = DownloadStore.storable("alac")
        assertEquals("m4a", alac?.extension)
        assertEquals("audio/mp4", alac?.mimeType)
    }

    @Test
    fun `codecs are matched however a source spells them`() {
        assertEquals("flac", DownloadStore.storable("FLAC")?.extension)
        assertEquals("flac", DownloadStore.storable(" x-flac ")?.extension)
    }

    @Test
    fun `an unknown or absent codec is nothing to file`() {
        // Every one of these falls the download through to YouTube's AAC, so
        // answering with a guess here would cost a file nothing can open.
        assertNull(DownloadStore.storable(null))
        assertNull(DownloadStore.storable(""))
        assertNull(DownloadStore.storable("opus"))
        assertNull(DownloadStore.storable("webm"))
        assertNull(DownloadStore.storable("dsf"))
    }

    @Test
    fun `youtube downloads retain their codec and resolved bitrate`() {
        assertEquals("OPUS · 160 kbps", youtubeDownloadBadge("webm", 160))
        assertEquals("AAC · 128 kbps", youtubeDownloadBadge("m4a", 128))
        assertNull(youtubeDownloadBadge("webm", 0))
    }

    // ---- What the file is called -------------------------------------------

    @Test
    fun `the name is title and artist, and carries the extension asked for`() {
        assertEquals(
            "Kesariya - Arijit Singh.flac",
            DownloadStore.fileNameFor(song("Kesariya", "Arijit Singh"), "flac"),
        )
    }

    @Test
    fun `characters a volume or a shell would object to are replaced`() {
        val name = DownloadStore.fileNameFor(song("A/B: C?", "D|E"), "m4a")
        assertEquals("A B C - D E.m4a", name)
    }

    @Test
    fun `a row with no title falls back to artist then video id`() {
        assertEquals("D E.m4a", DownloadStore.fileNameFor(song("", "D|E", "xyz789"), "m4a"))
        assertEquals("xyz789.m4a", DownloadStore.fileNameFor(song("", "", "xyz789"), "m4a"))
    }

    @Test
    fun `two artists with one title do not share a filename`() {
        assertFalse(
            DownloadStore.fileNameFor(song("Knockin' on Heaven's Door", "Bob Dylan", "v1"), "mp3") ==
                DownloadStore.fileNameFor(song("Knockin' on Heaven's Door", "Guns N' Roses", "v2"), "mp3"),
        )
    }

    @Test
    fun `the same artist and title gains a release then an identity only when needed`() {
        val row = song("Knockin' on Heaven's Door", "Bob Dylan", "dQw4w9WgXcQ")
            .copy(albumName = "Pat Garrett & Billy the Kid")
        val names = DownloadStore.fileNameCandidates(row, "mp3")
        assertEquals(
            listOf(
                "Knockin' on Heaven's Door - Bob Dylan.mp3",
                "Knockin' on Heaven's Door - Bob Dylan (Pat Garrett & Billy the Kid).mp3",
                "Knockin' on Heaven's Door - Bob Dylan [dQw4w9WgXcQ].mp3",
            ),
            names.map { it.name },
        )
        assertEquals(
            listOf(
                DownloadStore.NameKind.BASE,
                DownloadStore.NameKind.ALBUM,
                DownloadStore.NameKind.VIDEO_ID,
            ),
            names.map { it.kind },
        )
    }

    @Test
    fun `invisible formatting characters never make two names look alike`() {
        val name = DownloadStore.fileNameFor(
            song("Song\u200B", "Artist\u200E", "v1"),
            "mp3",
        )
        assertEquals("Song - Artist.mp3", name)
        assertFalse(name.contains('\u200B'))
        assertFalse(name.contains('\u200E'))
    }

    @Test
    fun `a long unicode name is clipped in bytes and keeps its extension`() {
        val long = "\u6771\u4EAC".repeat(120)
        val name = DownloadStore.fileNameFor(song(long, long, "v1"), "flac")
        assertTrue(name.toByteArray(Charsets.UTF_8).size <= 180)
        assertTrue(name.endsWith(".flac"))
        assertTrue(name.contains("\u6771\u4EAC"))
    }

    @Test
    fun `even a long release qualifier cannot make an illegal-length name`() {
        val row = song("Song", "Artist", "v1")
            .copy(albumName = "An Extremely Long Album Title ".repeat(40))
        DownloadStore.fileNameCandidates(row, "flac").forEach { candidate ->
            assertTrue(
                "${candidate.name} is too long",
                candidate.name.toByteArray(Charsets.UTF_8).size <= 180,
            )
            assertTrue(candidate.name.endsWith(".flac"))
        }
    }

    @Test
    fun `a name a Windows volume would reserve is escaped`() {
        assertEquals("_CON.mp3", DownloadStore.fileNameFor(song("CON", ""), "mp3"))
    }

    @Test
    fun `tags confirm only when they name this song`() {
        val row = song("Song", "Artist", "v1")
        val matching = DownloadStore.AudioTags("Song", "Artist", null, durationMs = null)
        val otherArtist = DownloadStore.AudioTags("Song", "Someone Else", null, durationMs = null)
        val missingArtist = DownloadStore.AudioTags("Song", null, null, durationMs = null)

        assertTrue(DownloadStore.tagsConfirm(matching, row))
        assertTrue(DownloadStore.tagsConflict(otherArtist, row))
        assertFalse(DownloadStore.tagsConfirm(otherArtist, row))
        assertFalse(DownloadStore.tagsConfirm(missingArtist, row))
    }

    @Test
    fun `duration is evidence for adopting a name but never for disowning a record`() {
        val row = song("Song", "Artist", "v1").copy(durationText = "4:00")
        val shorter = DownloadStore.AudioTags("Song", "Artist", null, durationMs = 120_000)

        // A length difference says the same-named file is probably a different
        // cut, so a download should not adopt it.
        assertTrue(DownloadStore.tagsConflict(shorter, row))
        // But a file this id already recorded is stronger evidence than a
        // duration read back from a container; do not invalidate it over that.
        assertFalse(DownloadStore.tagsConflict(shorter, row, considerDuration = false))
    }

    @Test
    fun `identity normalization is case and whitespace insensitive but keeps words`() {
        assertEquals(
            "knockin' on heaven's door",
            normalizeIdentityText("  Knockin'   on Heaven's Door "),
        )
        assertTrue(artistsCompatible("bob dylan", "bob dylan & the band"))
        assertFalse(artistsCompatible("bob dylan", "bob marley"))
    }

    // ---- What quality is kept ----------------------------------------------

    /**
     * Only the top rung is worth a source's own file. The rungs below it are AAC
     * rungs, and YouTube's AAC ladder is the more reliable fetch for those — so
     * asking a module for a transcode it would have to make is worse on both
     * counts.
     */
    @Test
    fun `only lossless asks a source for the file it holds`() {
        assertEquals(
            StreamRequest.Lossless,
            SourceResolver.requestForDownload(DownloadQuality.LOSSLESS),
        )
        assertEquals(StreamRequest.Best, SourceResolver.requestForDownload(DownloadQuality.HIGH))
        assertEquals(
            StreamRequest.Capped(128),
            SourceResolver.requestForDownload(DownloadQuality.STANDARD),
        )
    }

    /**
     * High means "the best rung there is", and the sentinel that says so must
     * not survive into a request as a literal 2-billion-kbps cap — the
     * difference between a ceiling nothing exceeds and no ceiling at all is
     * invisible until something starts formatting the number.
     */
    @Test
    fun `high is uncapped rather than capped very high`() {
        assertEquals(Int.MAX_VALUE, DownloadQuality.HIGH.maxKbps)
        assertTrue(SourceResolver.requestForDownload(DownloadQuality.HIGH) !is StreamRequest.Capped)
    }

    /** Every rung has to say what it costs, or the picker shows a blank line. */
    @Test
    fun `every download rung is describable`() {
        DownloadQuality.entries.forEach { quality ->
            assertTrue(quality.label.isNotBlank())
            assertTrue(quality.detail.isNotBlank())
            assertTrue(quality.perTrack.isNotBlank())
        }
    }

    // ---- When a download may start -----------------------------------------

    /**
     * The Wi-Fi-only gate, including the case that is easiest to get backwards:
     * offline. A null [AppSettings.meteredConnection] means there is no active
     * network at all, and refusing there would blame a Wi-Fi setting for an
     * outage — the download is let through to fail on the network and say so.
     */
    @Test
    fun `wifi-only refuses metered connections and nothing else`() {
        val wifiOnly = AppSettings.wifiOnlyDownloads.value
        val metered = AppSettings.meteredConnection.value
        try {
            AppSettings.wifiOnlyDownloads.value = true
            AppSettings.meteredConnection.value = true
            assertFalse(AppSettings.downloadsAllowedNow)

            AppSettings.meteredConnection.value = false
            assertTrue(AppSettings.downloadsAllowedNow)

            // Offline: not this setting's business.
            AppSettings.meteredConnection.value = null
            assertTrue(AppSettings.downloadsAllowedNow)

            // Off, and mobile data is fair game again.
            AppSettings.wifiOnlyDownloads.value = false
            AppSettings.meteredConnection.value = true
            assertTrue(AppSettings.downloadsAllowedNow)
        } finally {
            AppSettings.wifiOnlyDownloads.value = wifiOnly
            AppSettings.meteredConnection.value = metered
        }
    }

    /**
     * The two settings are independent on purpose, and this is the pairing that
     * proves it: a capped mobile-data *stream* must not quietly downgrade a
     * *file*. It used to — the ceiling was what decided whether a download could
     * be lossless, so someone with their own FLAC server streamed the FLAC and
     * downloaded a transcode of the same recording.
     */
    @Test
    fun `a capped streaming ceiling no longer decides what a download keeps`() {
        val cellular = AppSettings.audioQualityCellular.value
        val metered = AppSettings.meteredConnection.value
        try {
            AppSettings.audioQualityCellular.value = AudioQuality.LOW
            AppSettings.meteredConnection.value = true
            assertEquals(AudioQuality.LOW, AppSettings.effectiveAudioQuality)
            assertEquals(
                StreamRequest.Lossless,
                SourceResolver.requestForDownload(DownloadQuality.LOSSLESS),
            )
        } finally {
            AppSettings.audioQualityCellular.value = cellular
            AppSettings.meteredConnection.value = metered
        }
    }

    // ---- What a source's file really is -----------------------------------

    private fun bytes(vararg values: Int) = ByteArray(values.size) { values[it].toByte() }

    private fun sniffed(head: ByteArray, contentType: String = "", stated: String? = null) =
        Downloader.sniff(head, contentType, stated, totalBytes = null)

    private fun containerOf(head: ByteArray, stated: String? = null) =
        (sniffed(head, stated = stated) as? Downloader.Probe.File)?.container

    /**
     * Named for the bytes, not the label. An addon's `aac` and `mp3` used to
     * have nowhere to land and went to YouTube; JioSaavn's `mp4` always did.
     */
    @Test
    fun `a source file is filed by what its opening bytes are`() {
        assertEquals(Downloader.Container.FLAC, containerOf("fLaC\u0000\u0000".toByteArray()))
        assertEquals(Downloader.Container.MP4, containerOf("\u0000\u0000\u0000 ftypM4A ".toByteArray()))
        assertEquals(Downloader.Container.WAV, containerOf("RIFF\u0000\u0000\u0000\u0000WAVEfmt ".toByteArray()))
        assertEquals(Downloader.Container.OGG, containerOf("OggS\u0000\u0002".toByteArray()))
        assertEquals(Downloader.Container.WEBM, containerOf(bytes(0x1A, 0x45, 0xDF, 0xA3, 0x01)))
        assertEquals(Downloader.Container.ADTS, containerOf(bytes(0xFF, 0xF1, 0x50, 0x80)))
        assertEquals(Downloader.Container.MP3, containerOf(bytes(0xFF, 0xFB, 0x90, 0x64)))
        assertEquals(Downloader.Container.MP3, containerOf("ID3\u0004\u0000".toByteArray()))
        assertEquals(Downloader.Container.ADTS, containerOf("ID3\u0004\u0000".toByteArray(), stated = "aac"))
        assertEquals("m4a", Downloader.Container.MP4.extension)
        assertEquals("audio/mpeg", Downloader.Container.MP3.mimeType)
    }

    /**
     * The reference addon serves HLS from an extensionless `/dash/{id}` and
     * calls it FLAC. Fetched as a file, that was a tiny `.flac` reported as a
     * success; it has to be recognised as the index it is.
     */
    @Test
    fun `a manifest is recognised whatever its URL or label says`() {
        assertEquals(
            Downloader.Probe.Manifest(dash = false),
            sniffed("#EXTM3U\n#EXT-X-VERSION:7\n".toByteArray(), stated = "flac"),
        )
        assertEquals(
            Downloader.Probe.Manifest(dash = false),
            sniffed("﻿\n#EXTM3U\n".toByteArray()),
        )
        assertEquals(
            Downloader.Probe.Manifest(dash = true),
            sniffed("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<MPD xmlns=".toByteArray()),
        )
        assertEquals(
            Downloader.Probe.Manifest(dash = false),
            sniffed("garbage".toByteArray(), contentType = "application/vnd.apple.mpegurl"),
        )
    }

    @Test
    fun `bytes that are no audio container are not kept`() {
        assertNull(sniffed("<html><body>Not found".toByteArray()))
        assertNull(sniffed(ByteArray(0)))
        // AIFF has no extractor in the player, so a saved one could never play.
        assertNull(sniffed("FORM\u0000\u0000\u0000\u0000AIFFCOMM".toByteArray()))
    }

    /** A file whose source stated no bitrate is judged on its size over its length. */
    @Test
    fun `an unstated bitrate is measured from the file's size`() {
        // 9.6 MB over four minutes is 320 kbps.
        assertEquals(320, Downloads.estimatedKbps(9_600_000, 240))
        assertNull(Downloads.estimatedKbps(null, 240))
        assertNull(Downloads.estimatedKbps(9_600_000, null))
        assertNull(Downloads.estimatedKbps(9_600_000, 0))
    }

    @Test
    fun `custom download folder settings flow updates and clears correctly`() {
        AppSettings.downloadFolderUri.value = ""
        assertEquals("", AppSettings.downloadFolderUri.value)

        val customUri = "content://com.android.externalstorage.documents/tree/primary%3AMusic%2FCustomFolder"
        AppSettings.downloadFolderUri.value = customUri
        assertEquals(customUri, AppSettings.downloadFolderUri.value)

        AppSettings.downloadFolderUri.value = ""
        assertEquals("", AppSettings.downloadFolderUri.value)
    }

    @Test
    fun `default download folder is accessible`() {
        val dummyContext = object : android.content.ContextWrapper(null) {}
        assertTrue(DownloadStore.isFolderAccessible(dummyContext, ""))
    }

    /**
     * A delete the provider refuses must keep the record, so the row can be
     * tried again; dropping it would hide a file that is still on the device.
     * A file that was already gone before the attempt is settled either way.
     */
    @Test
    fun `a refused delete keeps the record until the file is gone`() {
        assertFalse(Downloads.deletionSettled(deleted = false, stillExists = true))
        assertTrue(Downloads.deletionSettled(deleted = false, stillExists = false))
        assertTrue(Downloads.deletionSettled(deleted = true, stillExists = true))
        assertTrue(Downloads.deletionSettled(deleted = true, stillExists = false))
    }

    // ---- Collision handling and recording identity -------------------------

    @Test
    fun `same title and artist with different albums does not adopt and picks album candidate`() {
        val albumA = song("Knockin' on Heaven's Door", "Bob Dylan", "vidA")
            .copy(albumName = "Pat Garrett & Billy the Kid")
        val albumB = song("Knockin' on Heaven's Door", "Bob Dylan", "vidB")
            .copy(albumName = "Before the Flood")

        val tagsA = DownloadStore.AudioTags(
            title = "Knockin' on Heaven's Door",
            artist = "Bob Dylan",
            album = "Pat Garrett & Billy the Kid",
            durationMs = 152_000L,
        )
        assertFalse(DownloadStore.tagsConfirm(tagsA, albumB))
        assertFalse(
            Downloads.shouldAdoptExistingCandidate(
                candidateKind = DownloadStore.NameKind.BASE,
                track = albumB,
                foundUri = "content://media/external/audio/media/101",
                tags = tagsA,
                hasContent = true,
                savedUrisByVideoId = mapOf("vidA" to "content://media/external/audio/media/101"),
            ),
        )
        val candidatesB = DownloadStore.fileNameCandidates(albumB, "mp3").map { it.name }
        assertEquals("Knockin' on Heaven's Door - Bob Dylan.mp3", candidatesB[0])
        assertEquals("Knockin' on Heaven's Door - Bob Dylan (Before the Flood).mp3", candidatesB[1])
        assertEquals("Knockin' on Heaven's Door - Bob Dylan [vidB].mp3", candidatesB[2])
        assertFalse(albumA.videoId == albumB.videoId)
    }

    @Test
    fun `case-only filename differences match in MediaStore and directory scans`() {
        assertTrue(
            DownloadStore.sameFileName(
                "Knockin' On Heaven's Door - Bob Dylan.mp3",
                "Knockin' on Heaven's Door - Bob Dylan.mp3",
            ),
        )
        val rows = sequenceOf(
            DownloadStore.MediaStoreRow(
                id = 42L,
                displayName = "Knockin' On Heaven's Door - Bob Dylan.mp3",
                relativePath = "Music/BitVinyl/",
            ),
        )
        assertEquals(
            42L,
            selectMatchingMediaStoreRowId(
                rows = rows,
                requestedName = "Knockin' on Heaven's Door - Bob Dylan.mp3",
            ),
        )

        val dir = Files.createTempDirectory("bitvinyl-case-test").toFile()
        try {
            val existing = File(dir, "Knockin' On Heaven's Door - Bob Dylan.mp3").apply { writeText("x") }
            val matched = DownloadStore.findMatchingFile(dir, "Knockin' on Heaven's Door - Bob Dylan.mp3")
            assertEquals(existing.name, matched?.name)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `unicode normalization differences match across NFC and NFD forms`() {
        val nfc = Normalizer.normalize("Café - Zoë.mp3", Normalizer.Form.NFC)
        val nfd = Normalizer.normalize("Café - Zoë.mp3", Normalizer.Form.NFD)
        assertFalse(nfc == nfd)
        assertTrue(DownloadStore.sameFileName(nfd, nfc))

        val fromNfdSong = DownloadStore.fileNameFor(
            song(
                Normalizer.normalize("Café", Normalizer.Form.NFD),
                Normalizer.normalize("Zoë", Normalizer.Form.NFD),
                "vNfd",
            ),
            "mp3",
        )
        assertEquals(nfc, fromNfdSong)

        val rows = sequenceOf(
            DownloadStore.MediaStoreRow(id = 77L, displayName = nfd, relativePath = "Music/BitVinyl/"),
        )
        assertEquals(77L, selectMatchingMediaStoreRowId(rows, nfc))
        assertEquals(
            DownloadStore.destinationReservationKey("public", nfd),
            DownloadStore.destinationReservationKey("public", nfc),
        )
    }

    @Test
    fun `same title with missing album never adopts another videoId recording`() {
        val singleNoAlbum = song("Knockin' on Heaven's Door", "Bob Dylan", "vidNoAlbum")
        val albumVersion = song("Knockin' on Heaven's Door", "Bob Dylan", "vidAlbum")
            .copy(albumName = "Pat Garrett & Billy the Kid")

        // When albumVersion is already saved at BASE, singleNoAlbum must not adopt it
        val tagsAlbum = DownloadStore.AudioTags(
            title = "Knockin' on Heaven's Door",
            artist = "Bob Dylan",
            album = "Pat Garrett & Billy the Kid",
            durationMs = 152_000L,
        )
        assertFalse(DownloadStore.tagsConfirm(tagsAlbum, singleNoAlbum))
        assertFalse(
            Downloads.shouldAdoptExistingCandidate(
                candidateKind = DownloadStore.NameKind.BASE,
                track = singleNoAlbum,
                foundUri = "content://media/external/audio/media/201",
                tags = tagsAlbum,
                hasContent = true,
                savedUrisByVideoId = mapOf("vidAlbum" to "content://media/external/audio/media/201"),
            ),
        )
        // And when singleNoAlbum is saved at BASE without an album tag, albumVersion must not adopt it either
        val tagsNoAlbum = DownloadStore.AudioTags(
            title = "Knockin' on Heaven's Door",
            artist = "Bob Dylan",
            album = null,
            durationMs = 152_000L,
        )
        assertFalse(DownloadStore.tagsConfirm(tagsNoAlbum, albumVersion))
        assertFalse(
            Downloads.shouldAdoptExistingCandidate(
                candidateKind = DownloadStore.NameKind.BASE,
                track = albumVersion,
                foundUri = "content://media/external/audio/media/202",
                tags = tagsNoAlbum,
                hasContent = true,
                savedUrisByVideoId = mapOf("vidNoAlbum" to "content://media/external/audio/media/202"),
            ),
        )
        // A VIDEO_ID candidate must not adopt a 0-byte empty file
        assertFalse(
            Downloads.shouldAdoptExistingCandidate(
                candidateKind = DownloadStore.NameKind.VIDEO_ID,
                track = singleNoAlbum,
                foundUri = "content://media/external/audio/media/203",
                tags = null,
                hasContent = false,
                savedUrisByVideoId = emptyMap(),
            ),
        )
        // Missing-album fallback uses [videoId] when BASE is taken
        assertEquals(
            listOf(
                "Knockin' on Heaven's Door - Bob Dylan.mp3",
                "Knockin' on Heaven's Door - Bob Dylan [vidNoAlbum].mp3",
            ),
            DownloadStore.fileNameCandidates(singleNoAlbum, "mp3").map { it.name },
        )
    }

    @Test
    fun `concurrent reservations block case-folded duplicates within the same storage scope`() {
        val publicKeyA = DownloadStore.destinationReservationKey("public", "Knockin' on Heaven's Door - Bob Dylan.mp3")
        val publicKeyB = DownloadStore.destinationReservationKey("public", "Knockin' On Heaven's Door - Bob Dylan.mp3")
        val safKey = DownloadStore.destinationReservationKey(
            "saf:content://com.android.externalstorage.documents/tree/primary%3AMusic%2FCustom",
            "Knockin' on Heaven's Door - Bob Dylan.mp3",
        )
        try {
            assertTrue(DownloadStore.tryReserveName(publicKeyA))
            assertFalse(DownloadStore.tryReserveName(publicKeyB))
            // Different storage destination scope (SAF vs public) is independent
            assertTrue(DownloadStore.tryReserveName(safKey))
        } finally {
            DownloadStore.releaseReservation(publicKeyA)
            DownloadStore.releaseReservation(safKey)
        }
        // Released reservation can be acquired again
        try {
            assertTrue(DownloadStore.tryReserveName(publicKeyB))
        } finally {
            DownloadStore.releaseReservation(publicKeyB)
        }
    }

    @Test
    fun `media store auto-suffix detection and relative path scoping`() {
        assertTrue(
            mediaStoreAssignedDifferentName(
                actualDisplayName = "Knockin' on Heaven's Door - Bob Dylan (1).mp3",
                requestedName = "Knockin' on Heaven's Door - Bob Dylan.mp3",
            ),
        )
        assertFalse(
            mediaStoreAssignedDifferentName(
                actualDisplayName = "Knockin' On Heaven's Door - Bob Dylan.mp3",
                requestedName = "Knockin' on Heaven's Door - Bob Dylan.mp3",
            ),
        )
        assertFalse(
            mediaStoreAssignedDifferentName(
                actualDisplayName = null,
                requestedName = "Knockin' on Heaven's Door - Bob Dylan.mp3",
            ),
        )

        // Unrelated folders whose names contain BitVinyl must not match, and
        // Music/BitVinyl wins over legacy Music/BitChord.
        assertEquals("music/bitvinyl", normalizeRelativePath("Music/BitVinyl/"))
        val rows = sequenceOf(
            DownloadStore.MediaStoreRow(1L, "Song - Artist.mp3", "Music/BitVinyl Backup/"),
            DownloadStore.MediaStoreRow(2L, "Song - Artist.mp3", "Download/BitVinyl/"),
            DownloadStore.MediaStoreRow(3L, "Song - Artist.mp3", "Music/BitChord/"),
            DownloadStore.MediaStoreRow(4L, "song - artist.mp3", "Music/BitVinyl/"),
        )
        assertEquals(4L, selectMatchingMediaStoreRowId(rows, "Song - Artist.mp3"))

        val onlyBackup = sequenceOf(
            DownloadStore.MediaStoreRow(1L, "Song - Artist.mp3", "Music/BitVinyl Backup/"),
        )
        assertNull(selectMatchingMediaStoreRowId(onlyBackup, "Song - Artist.mp3"))
    }
}
