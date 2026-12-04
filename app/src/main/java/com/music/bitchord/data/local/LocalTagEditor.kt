package com.music.bitchord.data.local

import android.content.Context
import android.media.MediaScannerConnection
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile

data class AudioTags(
    val title: String = "",
    val artist: String = "",
    val album: String = "",
    val year: String = "",
    val genre: String = "",
)

/**
 * Pure-Kotlin local audio tag reader/writer supporting MP3 (ID3v2.3) and FLAC (Vorbis Comments).
 * Preserves underlying audio frames intact and triggers Android MediaStore rescanning on save.
 */
object LocalTagEditor {

    fun readTags(file: File): AudioTags {
        if (!file.exists() || !file.isFile) return AudioTags()
        val ext = file.extension.lowercase()
        return when (ext) {
            "mp3" -> readId3v2(file)
            "flac" -> readFlacVorbis(file)
            else -> AudioTags()
        }
    }

    fun writeTags(file: File, tags: AudioTags, context: Context? = null): Boolean {
        if (!file.exists() || !file.isFile || !file.canWrite()) return false
        val ok = when (file.extension.lowercase()) {
            "mp3" -> writeId3v2(file, tags)
            "flac" -> writeFlacVorbis(file, tags)
            else -> false
        }
        if (ok && context != null) {
            runCatching {
                MediaScannerConnection.scanFile(context, arrayOf(file.absolutePath), null, null)
            }
        }
        return ok
    }

    // ---- MP3 / ID3v2.3 ---------------------------------------------------------------

    private fun readId3v2(file: File): AudioTags {
        RandomAccessFile(file, "r").use { raf ->
            if (raf.length() < 10) return AudioTags()
            val header = ByteArray(10)
            raf.readFully(header)
            if (header[0] != 'I'.code.toByte() || header[1] != 'D'.code.toByte() || header[2] != '3'.code.toByte()) {
                return AudioTags()
            }
            val tagSize = syncSafeToInt(header, 6)
            val data = ByteArray(tagSize.coerceAtMost((raf.length() - 10).toInt().coerceAtLeast(0)))
            raf.readFully(data)

            var pos = 0
            var title = ""
            var artist = ""
            var album = ""
            var year = ""
            var genre = ""

            while (pos + 10 <= data.size) {
                val frameId = String(data, pos, 4, Charsets.US_ASCII)
                if (frameId.all { it == '\u0000' }) break
                val frameSize = ((data[pos + 4].toInt() and 0xFF) shl 24) or
                    ((data[pos + 5].toInt() and 0xFF) shl 16) or
                    ((data[pos + 6].toInt() and 0xFF) shl 8) or
                    (data[pos + 7].toInt() and 0xFF)
                pos += 10
                if (frameSize <= 0 || pos + frameSize > data.size) break
                val text = decodeId3Text(data, pos, frameSize)
                when (frameId) {
                    "TIT2" -> title = text
                    "TPE1" -> artist = text
                    "TALB" -> album = text
                    "TYER", "TDRC" -> year = text
                    "TCON" -> genre = text
                }
                pos += frameSize
            }
            return AudioTags(title, artist, album, year, genre)
        }
    }

    private fun writeId3v2(file: File, tags: AudioTags): Boolean {
        val original = file.readBytes()
        val audioOffset = if (original.size >= 10 &&
            original[0] == 'I'.code.toByte() &&
            original[1] == 'D'.code.toByte() &&
            original[2] == '3'.code.toByte()
        ) {
            10 + syncSafeToInt(original, 6)
        } else {
            0
        }
        val audioPayload = if (audioOffset <= original.size) original.copyOfRange(audioOffset, original.size) else original

        val frames = ByteArrayOutputStream()
        fun addFrame(id: String, value: String) {
            if (value.isBlank()) return
            val encoded = value.toByteArray(Charsets.UTF_8)
            val frameSize = 1 + encoded.size
            frames.write(id.toByteArray(Charsets.US_ASCII))
            frames.write((frameSize ushr 24) and 0xFF)
            frames.write((frameSize ushr 16) and 0xFF)
            frames.write((frameSize ushr 8) and 0xFF)
            frames.write(frameSize and 0xFF)
            frames.write(0)
            frames.write(0)
            frames.write(3) // UTF-8 encoding byte
            frames.write(encoded)
        }

        addFrame("TIT2", tags.title)
        addFrame("TPE1", tags.artist)
        addFrame("TALB", tags.album)
        addFrame("TYER", tags.year)
        addFrame("TCON", tags.genre)

        val frameBytes = frames.toByteArray()
        val out = ByteArrayOutputStream(10 + frameBytes.size + audioPayload.size)
        out.write("ID3".toByteArray(Charsets.US_ASCII))
        out.write(3) // ID3v2.3
        out.write(0)
        out.write(0)
        out.write(intToSyncSafe(frameBytes.size))
        out.write(frameBytes)
        out.write(audioPayload)

        file.writeBytes(out.toByteArray())
        return true
    }

    private fun decodeId3Text(data: ByteArray, offset: Int, len: Int): String {
        if (len <= 1) return ""
        val enc = data[offset].toInt() and 0xFF
        val charset = when (enc) {
            1, 2 -> Charsets.UTF_16
            3 -> Charsets.UTF_8
            else -> Charsets.ISO_8859_1
        }
        return String(data, offset + 1, len - 1, charset).trimEnd('\u0000')
    }

    private fun syncSafeToInt(b: ByteArray, off: Int): Int =
        ((b[off].toInt() and 0x7F) shl 21) or
            ((b[off + 1].toInt() and 0x7F) shl 14) or
            ((b[off + 2].toInt() and 0x7F) shl 7) or
            (b[off + 3].toInt() and 0x7F)

    private fun intToSyncSafe(v: Int): ByteArray = byteArrayOf(
        ((v ushr 21) and 0x7F).toByte(),
        ((v ushr 14) and 0x7F).toByte(),
        ((v ushr 7) and 0x7F).toByte(),
        (v and 0x7F).toByte(),
    )

    // ---- FLAC / Vorbis Comments ------------------------------------------------------

    private fun readFlacVorbis(file: File): AudioTags {
        val bytes = file.readBytes()
        if (bytes.size < 8 || String(bytes, 0, 4, Charsets.US_ASCII) != "fLaC") return AudioTags()
        var pos = 4
        while (pos + 4 <= bytes.size) {
            val header = bytes[pos].toInt() and 0xFF
            val isLast = (header and 0x80) != 0
            val type = header and 0x7F
            val len = ((bytes[pos + 1].toInt() and 0xFF) shl 16) or
                ((bytes[pos + 2].toInt() and 0xFF) shl 8) or
                (bytes[pos + 3].toInt() and 0xFF)
            pos += 4
            if (pos + len > bytes.size) break
            if (type == 4) {
                return parseVorbisBlock(bytes, pos, len)
            }
            pos += len
            if (isLast) break
        }
        return AudioTags()
    }

    private fun writeFlacVorbis(file: File, tags: AudioTags): Boolean {
        val bytes = file.readBytes()
        if (bytes.size < 8 || String(bytes, 0, 4, Charsets.US_ASCII) != "fLaC") return false
        val blocks = mutableListOf<Pair<Int, ByteArray>>()
        var pos = 4
        while (pos + 4 <= bytes.size) {
            val header = bytes[pos].toInt() and 0xFF
            val isLast = (header and 0x80) != 0
            val type = header and 0x7F
            val len = ((bytes[pos + 1].toInt() and 0xFF) shl 16) or
                ((bytes[pos + 2].toInt() and 0xFF) shl 8) or
                (bytes[pos + 3].toInt() and 0xFF)
            pos += 4
            if (pos + len > bytes.size) return false
            if (type != 4) {
                blocks.add(type to bytes.copyOfRange(pos, pos + len))
            }
            pos += len
            if (isLast) break
        }
        val audioFrames = bytes.copyOfRange(pos, bytes.size)
        blocks.add(4 to buildVorbisBlock(tags))

        val out = ByteArrayOutputStream(bytes.size + 256)
        out.write("fLaC".toByteArray(Charsets.US_ASCII))
        blocks.forEachIndexed { idx, (type, payload) ->
            val lastFlag = if (idx == blocks.lastIndex) 0x80 else 0
            out.write(lastFlag or (type and 0x7F))
            out.write((payload.size ushr 16) and 0xFF)
            out.write((payload.size ushr 8) and 0xFF)
            out.write(payload.size and 0xFF)
            out.write(payload)
        }
        out.write(audioFrames)
        file.writeBytes(out.toByteArray())
        return true
    }

    private fun parseVorbisBlock(bytes: ByteArray, offset: Int, len: Int): AudioTags {
        var p = offset
        fun readLeInt(): Int {
            val v = (bytes[p].toInt() and 0xFF) or
                ((bytes[p + 1].toInt() and 0xFF) shl 8) or
                ((bytes[p + 2].toInt() and 0xFF) shl 16) or
                ((bytes[p + 3].toInt() and 0xFF) shl 24)
            p += 4
            return v
        }
        if (p + 4 > offset + len) return AudioTags()
        val vendorLen = readLeInt()
        p += vendorLen.coerceAtLeast(0)
        if (p + 4 > offset + len) return AudioTags()
        val count = readLeInt()

        var title = ""
        var artist = ""
        var album = ""
        var year = ""
        var genre = ""

        repeat(count.coerceAtMost(256)) {
            if (p + 4 > offset + len) return@repeat
            val cLen = readLeInt()
            if (cLen < 0 || p + cLen > offset + len) return@repeat
            val comment = String(bytes, p, cLen, Charsets.UTF_8)
            p += cLen
            val key = comment.substringBefore('=').uppercase()
            val value = comment.substringAfter('=', "")
            when (key) {
                "TITLE" -> title = value
                "ARTIST" -> artist = value
                "ALBUM" -> album = value
                "DATE", "YEAR" -> year = value
                "GENRE" -> genre = value
            }
        }
        return AudioTags(title, artist, album, year, genre)
    }

    private fun buildVorbisBlock(tags: AudioTags): ByteArray {
        val out = ByteArrayOutputStream()
        fun writeLeInt(v: Int) {
            out.write(v and 0xFF)
            out.write((v ushr 8) and 0xFF)
            out.write((v ushr 16) and 0xFF)
            out.write((v ushr 24) and 0xFF)
        }
        val vendor = "Hemu TagEditor".toByteArray(Charsets.UTF_8)
        writeLeInt(vendor.size)
        out.write(vendor)

        val entries = buildList {
            if (tags.title.isNotBlank()) add("TITLE=${tags.title}")
            if (tags.artist.isNotBlank()) add("ARTIST=${tags.artist}")
            if (tags.album.isNotBlank()) add("ALBUM=${tags.album}")
            if (tags.year.isNotBlank()) add("DATE=${tags.year}")
            if (tags.genre.isNotBlank()) add("GENRE=${tags.genre}")
        }
        writeLeInt(entries.size)
        entries.forEach { entry ->
            val b = entry.toByteArray(Charsets.UTF_8)
            writeLeInt(b.size)
            out.write(b)
        }
        return out.toByteArray()
    }
}
