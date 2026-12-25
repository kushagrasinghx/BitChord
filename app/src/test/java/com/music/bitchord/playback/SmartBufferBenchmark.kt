package com.music.bitchord.playback

import com.music.bitchord.data.sources.StreamFormat
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Test
import java.io.File
import java.nio.file.Files
import kotlin.math.ceil
import kotlin.math.roundToInt

/**
 * Local, deterministic benchmark for Smart Track Buffering.
 *
 * Prints one line per format and bitrate so before/after numbers can be
 * compared under the same simulated link. Not a pass/fail test.
 */
class SmartBufferBenchmark {

    private val directory: File = Files.createTempDirectory("smart-buffer-bench").toFile()

    @After
    fun tearDown() {
        directory.deleteRecursively()
    }

    @Test
    fun `benchmark ranged fetch across formats and bitrates`() = runBlocking {
        val networkBytesPerSecond = 8L * 1024 * 1024
        val rttMs = 40L
        val cases = listOf(
            FormatCase(
                "MP3 128k", "mp3", StreamFormat(codec = "mp3", kbps = 128), 128, 180,
            ),
            FormatCase(
                "AAC 256k", "m4a", StreamFormat(codec = "aac", kbps = 256), 256, 180,
            ),
            FormatCase(
                "Opus 160k", "webm", StreamFormat(codec = "opus", kbps = 160), 160, 180,
            ),
            FormatCase(
                "FLAC CD 16/44", "flac", StreamFormat(codec = "flac", sampleRateHz = 44_100, bitDepth = 16), 900, 45,
            ),
            FormatCase(
                "FLAC Hi-Res 24/192", "flac", StreamFormat(codec = "flac", sampleRateHz = 192_000, bitDepth = 24),
                10_000, 12,
            ),
            FormatCase(
                "ALAC 24/96", "m4a", StreamFormat(codec = "alac", sampleRateHz = 96_000, bitDepth = 24), 4_600, 16,
            ),
            FormatCase(
                "WAV 16/48", "wav", StreamFormat(codec = "wav", sampleRateHz = 48_000, bitDepth = 16), 1_536, 20,
            ),
            FormatCase(
                "DSD64 DSF", "dsf", StreamFormat(codec = "dsf", sampleRateHz = 2_822_400, bitDepth = 1), 5_645, 10,
            ),
        )

        println("BENCH_FETCH network=${networkBytesPerSecond / 1024 / 1024}MiB/s rtt=${rttMs}ms")
        println("name\tbytes\trequests\tpeakConn\telapsedMs\tMbps\tfirstHalfMs")
        for (case in cases) {
            val bytes = ceil(case.kbps * 1000.0 / 8.0 * case.durationSec).toInt()
            val payload = makePayload(case, bytes)
            val network = FakeRangeNetwork(payload, networkBytesPerSecond, rttMs)
            val destination = File(directory, "${case.name.replace(Regex("[^A-Za-z0-9]"), "_")}.part")
            val url = "https://bench.example/audio?clen=${payload.size}"
            val fetcher = SmartBufferFetcher(network, chunkBytes = 2L * 1024 * 1024)
            fetcher.profile = SmartBufferProtocol.profileFor(
                format = case.format,
                durationSec = case.durationSec,
                totalBytes = payload.size.toLong(),
                url = url,
            )
            val started = System.nanoTime()
            var halfAt = 0L
            val total = fetcher.fetch(
                url = url,
                headers = emptyMap(),
                destination = destination,
                totalHint = payload.size.toLong(),
                onProgress = { written, _ ->
                    if (halfAt == 0L && written >= payload.size / 2) {
                        halfAt = System.nanoTime()
                    }
                },
            )
            val elapsedMs = (System.nanoTime() - started) / 1_000_000.0
            val halfMs = if (halfAt == 0L) elapsedMs else (halfAt - started) / 1_000_000.0
            check(total == payload.size.toLong())
            check(destination.length() == total)
            val mbps = total * 8.0 / (elapsedMs / 1000.0) / 1_000_000.0
            println(
                "${case.name}\t${payload.size}\t${network.requests.get()}\t${network.maxActive.get()}\t" +
                    "${elapsedMs.roundToInt()}\t${"%.1f".format(mbps)}\t${halfMs.roundToInt()}",
            )
            destination.delete()
        }
    }

    private data class FormatCase(
        val name: String,
        val kind: String,
        val format: StreamFormat,
        val kbps: Int,
        val durationSec: Int,
    )

    private fun makePayload(case: FormatCase, size: Int): ByteArray {
        val bytes = ByteArray(size) { index -> (index % 251).toByte() }
        val magic = when (case.kind) {
            "flac" -> "fLaC".toByteArray()
            "mp3" -> "ID3\u0004".toByteArray(Charsets.ISO_8859_1)
            "m4a" -> byteArrayOf(0, 0, 0, 0x20) + "ftypM4A ".toByteArray()
            "webm" -> byteArrayOf(0x1A, 0x45, 0xDF.toByte(), 0xA3.toByte())
            "wav" -> "RIFF".toByteArray() + ByteArray(4) + "WAVE".toByteArray()
            "dsf" -> "DSD ".toByteArray()
            else -> "fLaC".toByteArray()
        }
        magic.copyInto(bytes)
        return bytes
    }
}
