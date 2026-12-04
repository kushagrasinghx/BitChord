package com.music.bitchord.recognition

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64
import java.util.UUID

data class RecognizedTrack(
    val title: String,
    val artist: String,
    val album: String? = null,
    val coverUrl: String? = null,
)

sealed interface RecognitionResult {
    data class Match(val track: RecognizedTrack) : RecognitionResult
    data object NoMatch : RecognitionResult
    data class Error(val message: String) : RecognitionResult
}

/**
 * Ambient music recognition using Android `AudioRecord` (16 kHz mono PCM)
 * and Shazam / AudD-compatible recognition endpoints.
 */
object ShazamRecognizer {
    private const val SAMPLE_RATE = 16_000
    private const val RECORD_SECONDS = 5
    private val json = Json { ignoreUnknownKeys = true }

    fun hasMicPermission(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    @SuppressLint("MissingPermission")
    suspend fun recordAndIdentify(
        context: Context,
        recognitionEndpoint: String = DEFAULT_ENDPOINT,
    ): RecognitionResult = withContext(Dispatchers.IO) {
        if (!hasMicPermission(context)) {
            return@withContext RecognitionResult.Error("Microphone permission is required for song recognition.")
        }

        val minBuf = AudioRecord.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        ).coerceAtLeast(4096)

        val recorder = AudioRecord(
            MediaRecorder.AudioSource.MIC,
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
            minBuf * 2,
        )

        if (recorder.state != AudioRecord.STATE_INITIALIZED) {
            recorder.release()
            return@withContext RecognitionResult.Error("Could not initialize microphone.")
        }

        val targetBytes = SAMPLE_RATE * 2 * RECORD_SECONDS
        val pcmOut = ByteArrayOutputStream(targetBytes)
        val buffer = ByteArray(minBuf)

        try {
            recorder.startRecording()
            while (pcmOut.size() < targetBytes) {
                val read = recorder.read(buffer, 0, buffer.size)
                if (read > 0) pcmOut.write(buffer, 0, read) else break
            }
        } finally {
            runCatching { recorder.stop() }
            recorder.release()
        }

        val wavBytes = wrapPcmAsWav(pcmOut.toByteArray(), SAMPLE_RATE)
        identifyWav(wavBytes, recognitionEndpoint)
    }

    internal fun identifyWav(wavBytes: ByteArray, endpoint: String): RecognitionResult {
        return runCatching {
            val b64 = Base64.getEncoder().encodeToString(wavBytes)
            val payload = """{"audio":"$b64","sampleRate":$SAMPLE_RATE,"timezone":"UTC","uuid":"${UUID.randomUUID()}"}"""
            val conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                connectTimeout = 8_000
                readTimeout = 15_000
                setRequestProperty("Content-Type", "application/json")
                setRequestProperty("User-Agent", "Hemu-Android/1.0")
            }
            conn.outputStream.use { it.write(payload.toByteArray(Charsets.UTF_8)) }
            val body = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            parseRecognitionResponse(body)
        }.getOrElse { err ->
            RecognitionResult.Error(err.message ?: "Recognition request failed")
        }
    }

    /** Parses both Shazam (`track` object) and AudD (`result` object) JSON payloads. */
    fun parseRecognitionResponse(rawJson: String): RecognitionResult {
        val root = runCatching { json.parseToJsonElement(rawJson).jsonObject }.getOrNull()
            ?: return RecognitionResult.Error("Invalid recognition response")

        // Shazam format
        val shazamTrack = root["track"]?.jsonObject
        if (shazamTrack != null) {
            val title = shazamTrack["title"]?.jsonPrimitive?.contentOrNull
            val artist = shazamTrack["subtitle"]?.jsonPrimitive?.contentOrNull
            if (!title.isNullOrBlank() && !artist.isNullOrBlank()) {
                val cover = shazamTrack["images"]?.jsonObject?.get("coverart")?.jsonPrimitive?.contentOrNull
                val album = shazamTrack["sections"]?.jsonArray
                    ?.firstOrNull()?.jsonObject?.get("metadata")?.jsonArray
                    ?.firstOrNull { it.jsonObject["title"]?.jsonPrimitive?.contentOrNull == "Album" }
                    ?.jsonObject?.get("text")?.jsonPrimitive?.contentOrNull
                return RecognitionResult.Match(RecognizedTrack(title = title, artist = artist, album = album, coverUrl = cover))
            }
        }

        // AudD format
        val audd = root["result"]?.jsonObject
        if (audd != null) {
            val title = audd["title"]?.jsonPrimitive?.contentOrNull
            val artist = audd["artist"]?.jsonPrimitive?.contentOrNull
            if (!title.isNullOrBlank() && !artist.isNullOrBlank()) {
                val album = audd["album"]?.jsonPrimitive?.contentOrNull
                return RecognitionResult.Match(RecognizedTrack(title = title, artist = artist, album = album))
            }
        }

        return RecognitionResult.NoMatch
    }

    internal fun wrapPcmAsWav(pcm: ByteArray, sampleRate: Int): ByteArray {
        val out = ByteBuffer.allocate(44 + pcm.size).order(ByteOrder.LITTLE_ENDIAN)
        out.put("RIFF".toByteArray(Charsets.US_ASCII))
        out.putInt(36 + pcm.size)
        out.put("WAVE".toByteArray(Charsets.US_ASCII))
        out.put("fmt ".toByteArray(Charsets.US_ASCII))
        out.putInt(16)
        out.putShort(1)
        out.putShort(1)
        out.putInt(sampleRate)
        out.putInt(sampleRate * 2)
        out.putShort(2)
        out.putShort(16)
        out.put("data".toByteArray(Charsets.US_ASCII))
        out.putInt(pcm.size)
        out.put(pcm)
        return out.array()
    }

    private const val DEFAULT_ENDPOINT = "https://amp.shazam.com/discovery/v5/en/US/android/-/tag"
}
