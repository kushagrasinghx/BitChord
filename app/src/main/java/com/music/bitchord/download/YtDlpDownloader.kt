package com.music.bitchord.download

import android.content.Context
import android.media.MediaMetadataRetriever
import com.music.bitchord.auth.AuthStore
import com.music.bitchord.data.DebugLog as Log
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import com.yausername.youtubedl_android.YoutubeDLResponse
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.File
import java.io.InputStream
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.ZipInputStream

/**
 * What the downloader asks for, and from which clients, when a video refuses
 * the first answer.
 *
 * Kept out of [YtDlpDownloader] itself so the policy is a value that can be
 * read and tested without starting yt-dlp. This is the whole fix for the
 * videos that used to fail with "Requested format is not available": ask for
 * the best audio the extractor has, and if that client cannot provide it, ask
 * another one rather than retrying the same request.
 */
internal object YtDlpFormatSelection {

    /**
     * Best audio, but prefer a direct HTTPS stream over an HLS manifest.
     *
     * HLS is where Android's extractor most often ends a download with
     * `Did not get any data blocks`: YouTube's segmented formats are the ones
     * that break under the bundled fragment downloader even while the desktop
     * build of the same yt-dlp finishes them. The first two terms therefore
     * ask for an audio-only then a combined HTTPS format; only a video that
     * publishes nothing but a manifest reaches the old `bestaudio/best`.
     *
     * Deliberately no hardcoded format id: `bestaudio`/`best` follow whatever
     * the extractor offers for this video.
     */
    const val SELECTOR = "bestaudio[protocol=https]/best[protocol=https]/bestaudio/best"

    /**
     * One request worth making, and why it differs from the one before it.
     *
     * `visionos` is yt-dlp's no-JavaScript client and the only one on Android
     * that returns adaptive audio-only streams without a PO token. `android`
     * is the fallback for videos visionos refuses (made-for-kids uploads are
     * the common case). The null attempt lets yt-dlp choose its own defaults,
     * which is also the only one that accepts cookies.
     *
     * The last attempt asks the HLS downloader to use FFmpeg instead of the
     * native one. It is reached only when every HTTPS expression and client
     * failed, so it costs nothing for the ordinary case and gives manifest-only
     * videos a second implementation rather than repeating a known-broken one.
     */
    class Attempt(
        val playerClient: String?,
        val hlsPreferFfmpeg: Boolean = false,
    )

    val ATTEMPTS: List<Attempt> = listOf(
        Attempt("visionos,android"),
        Attempt("android"),
        Attempt(null),
        Attempt("visionos,android", hlsPreferFfmpeg = true),
    )

    /** The clients, in order, for callers that only care about that part. */
    val CLIENTS: List<String?> = ATTEMPTS.map { it.playerClient }

    /** Failures a different client, format expression or HLS implementation can plausibly fix. */
    fun retryable(kind: YtDlpFailureKind): Boolean = when (kind) {
        YtDlpFailureKind.FORMAT,
        YtDlpFailureKind.INCOMPLETE,
        YtDlpFailureKind.EXTRACTOR,
        YtDlpFailureKind.SIGN_IN -> true
        YtDlpFailureKind.NETWORK,
        YtDlpFailureKind.FFMPEG,
        YtDlpFailureKind.OUTPUT,
        YtDlpFailureKind.INIT -> false
    }

    /** True when [kind] at 0-based [attempt] leaves another request to make. */
    fun shouldTryNext(kind: YtDlpFailureKind, attempt: Int): Boolean =
        retryable(kind) && attempt < ATTEMPTS.lastIndex

    /**
     * True when [failure] at 0-based [attempt] can plausibly be resolved by
     * another client or HLS implementation.
     *
     * YouTube's `HTTP Error 403: Forbidden` (often paired with SABR-only
     * experiments on `android`/`visionos`) is client-specific rather than a
     * device network outage, so falling through to the default clients still
     * recovers the track.
     */
    fun shouldTryNext(failure: YtDlpFailure, attempt: Int): Boolean =
        shouldTryNext(failure.kind, attempt) ||
            (attempt < ATTEMPTS.lastIndex && isClientHttpRejection(failure.rawOutput))

    private fun isClientHttpRejection(rawOutput: String): Boolean {
        val text = rawOutput.lowercase()
        return "http error 403" in text || "sabr" in text
    }

    /**
     * Whether [playerClient] accepts YouTube cookies.
     *
     * `visionos` and `android` do not support cookies; passing a `Cookie`
     * header causes yt-dlp to skip them completely.
     */
    fun supportsCookies(playerClient: String?): Boolean = playerClient == null
}

/**
 * Downloads audio via yt-dlp and converts to high-quality MP3 directly within Android.
 */
object YtDlpDownloader {

    private const val TAG = "BitChord"

    /** Per-attempt backstop. A worker must not be pinned forever by a stalled extractor. */
    private const val ATTEMPT_TIMEOUT_MS = 5 * 60 * 1000L

    @Volatile
    private var initialized = false
    private val initLock = Any()

    @Volatile
    var lastInitError: Throwable? = null
        private set

    /**
     * Ensures native binaries and zip archives exist on disk.
     * On devices or custom ROMs where PackageManager did not extract .zip.so files into nativeLibraryDir,
     * this extracts them directly from the APK into internal storage and points nativeLibraryDir to it.
     */
    private fun ensureNativeLibraries(app: Context) {
        val nativeLibDir = File(app.applicationInfo.nativeLibraryDir)
        val pythonZip = File(nativeLibDir, "libpython.zip.so")
        val ffmpegZip = File(nativeLibDir, "libffmpeg.zip.so")
        if (pythonZip.exists() && pythonZip.length() > 0 && ffmpegZip.exists() && ffmpegZip.length() > 0) {
            return
        }

        // Fallback: extract directly from the APK file(s) into no_backup/youtubedl-bin
        val fallbackBinDir = File(app.noBackupFilesDir, "youtubedl-bin").apply { mkdirs() }
        val fallbackPythonZip = File(fallbackBinDir, "libpython.zip.so")
        val fallbackFfmpegZip = File(fallbackBinDir, "libffmpeg.zip.so")

        if (!fallbackPythonZip.exists() || fallbackPythonZip.length() == 0L ||
            !fallbackFfmpegZip.exists() || fallbackFfmpegZip.length() == 0L
        ) {
            val apkPaths = mutableListOf<String>()
            app.applicationInfo.sourceDir?.let { apkPaths.add(it) }
            app.applicationInfo.splitSourceDirs?.let { apkPaths.addAll(it) }

            val supportedAbis = android.os.Build.SUPPORTED_ABIS
            val neededLibs = listOf(
                "libpython.zip.so",
                "libffmpeg.zip.so",
                "libpython.so",
                "libffmpeg.so",
                "libqjs.so",
            )

            for (apkPath in apkPaths) {
                val apkFile = File(apkPath)
                if (!apkFile.exists()) continue
                runCatching {
                    java.util.zip.ZipFile(apkFile).use { zip ->
                        for (libName in neededLibs) {
                            val targetFile = File(fallbackBinDir, libName)
                            if (targetFile.exists() && targetFile.length() > 0) continue

                            for (abi in supportedAbis) {
                                val entry = zip.getEntry("lib/$abi/$libName")
                                if (entry != null) {
                                    zip.getInputStream(entry).use { input ->
                                        targetFile.outputStream().use { output ->
                                            input.copyTo(output)
                                        }
                                    }
                                    targetFile.setExecutable(true, false)
                                    break
                                }
                            }
                        }
                    }
                }.onFailure {
                    android.util.Log.w(TAG, "Fallback extraction from $apkPath failed: ${it.message}")
                }
            }
        }

        if (fallbackPythonZip.exists() && fallbackPythonZip.length() > 0) {
            app.applicationInfo.nativeLibraryDir = fallbackBinDir.absolutePath
            runCatching {
                val field = YoutubeDL::class.java.getDeclaredField("binDir").apply { isAccessible = true }
                field.set(null, fallbackBinDir)
            }
            runCatching {
                val field = FFmpeg::class.java.getDeclaredField("binDir").apply { isAccessible = true }
                field.set(null, fallbackBinDir)
            }
            android.util.Log.i(TAG, "Using fallback native library directory: ${fallbackBinDir.absolutePath}")
        }
    }

    fun init(context: Context) {
        if (initialized) return
        synchronized(initLock) {
            if (!initialized) {
                try {
                    val app = context.applicationContext
                    // Ensure native libraries exist before initializing
                    ensureNativeLibraries(app)

                    // Install the bundled yt-dlp only when it is actually newer
                    // than what is already on disk. Size was a poor proxy:
                    // the nightly updater installs a smaller, newer build, and
                    // the next process start used to overwrite it with the
                    // older bundled one — undoing the update before it could
                    // help. Compare the versions embedded in the zipapps.
                    runCatching {
                        val ytdlpDir = File(app.noBackupFilesDir, "youtubedl-android/yt-dlp")
                        val ytdlpFile = File(ytdlpDir, "yt-dlp")
                        val rawBytes = app.resources.openRawResource(com.music.bitchord.R.raw.ytdlp)
                            .use { it.readBytes() }
                        val bundledVersion = readYtDlpVersion(rawBytes.inputStream())
                        val installedVersion = ytdlpFile
                            .takeIf { it.isFile && it.length() > 0L }
                            ?.inputStream()
                            ?.use { readYtDlpVersion(it) }
                        val install = !ytdlpFile.isFile ||
                            ytdlpFile.length() == 0L ||
                            (bundledVersion != null &&
                                (installedVersion == null ||
                                    ytDlpVersionIsNewer(bundledVersion, installedVersion)))
                        if (install) {
                            ytdlpDir.mkdirs()
                            ytdlpFile.writeBytes(rawBytes)
                            ytdlpFile.setExecutable(true, false)
                            android.util.Log.i(
                                TAG,
                                "Installed bundled yt-dlp $bundledVersion (was $installedVersion) at ${ytdlpFile.absolutePath}",
                            )
                        } else if (!ytdlpFile.canExecute()) {
                            ytdlpFile.setExecutable(true, false)
                        }
                    }.onFailure {
                        android.util.Log.w(TAG, "Could not sync bundled yt-dlp: ${it.message}")
                    }

                    YoutubeDL.getInstance().init(app)
                    FFmpeg.getInstance().init(app)
                    initialized = true
                    lastInitError = null
                    android.util.Log.i(TAG, "yt-dlp and FFmpeg successfully initialized")
                    Log.d(TAG, "yt-dlp and FFmpeg successfully initialized")

                    // Background update check for yt-dlp nightly
                    CoroutineScope(Dispatchers.IO).launch {
                        runCatching {
                            YoutubeDL.getInstance().updateYoutubeDL(app, YoutubeDL.UpdateChannel.NIGHTLY)
                        }.onFailure {
                            Log.d(TAG, "yt-dlp background update check: ${it.message}")
                        }
                    }
                } catch (e: Throwable) {
                    lastInitError = e
                    android.util.Log.e(TAG, "Failed to initialize yt-dlp / FFmpeg", e)
                    Log.e(TAG, "Failed to initialize yt-dlp / FFmpeg", e)
                    throw e
                }
            }
        }
    }

    private fun buildRequest(
        context: Context,
        url: String,
        outputTemplate: String,
        attempt: YtDlpFormatSelection.Attempt,
    ): YoutubeDLRequest {
        return YoutubeDLRequest(url).apply {
            addOption("-f", YtDlpFormatSelection.SELECTOR)
            addOption("-x")
            addOption("--audio-format", "mp3")
            // Best VBR MP3. The source is the ceiling, so this never claims a
            // bitrate the stream did not have; it only avoids throwing away
            // quality the stream did have.
            addOption("--audio-quality", "0")
            addOption("--no-playlist")
            addOption("--no-check-certificates")
            addOption("--no-update")
            // A stalled socket should become a readable failure rather than a
            // worker that never comes back. The outer watchdog is the backstop
            // for a process that ignores these.
            addOption("--socket-timeout", "30")
            addOption("--retries", "3")
            addOption("--fragment-retries", "5")
            if (attempt.hlsPreferFfmpeg) {
                // The modern spelling of the old --hls-prefer-ffmpeg, which
                // current yt-dlp releases no longer accept. The bundled FFmpeg
                // path is passed by the library itself.
                addOption("--downloader", "m3u8:ffmpeg")
            }
            if (attempt.playerClient != null) {
                addOption("--extractor-args", "youtube:player_client=${attempt.playerClient}")
            }
            if (YtDlpFormatSelection.supportsCookies(attempt.playerClient)) {
                val cookie = runCatching { AuthStore(context).cookie }.getOrNull()
                if (!cookie.isNullOrBlank()) {
                    addOption("--add-header", "Cookie: ${cookie.trim()}")
                }
            }
            addOption("-o", outputTemplate)
        }
    }

    /**
     * Run one yt-dlp attempt, with a watchdog that stops the native process.
     *
     * `execute` is a blocking call into Python; cancelling the coroutine alone
     * does not interrupt it. The job-completion hook and the watchdog both call
     * [cancel], which destroys the process and its children, so neither a
     * cancelled download nor an attempt that never makes progress can leave a
     * worker pinned for the life of the app.
     */
    private suspend fun executeYtDlp(
        request: YoutubeDLRequest,
        videoId: String,
        onProgress: (fraction: Float) -> Unit,
    ): YoutubeDLResponse {
        val finished = AtomicBoolean(false)
        val timedOut = AtomicBoolean(false)
        val job = currentCoroutineContext()[Job]
        // `execute` blocks in Python and never checks a cancellation flag, so a
        // cancelled coroutine cannot stop it by itself. Watching the job from
        // outside is what turns "the user pressed cancel" into the native
        // process being destroyed instead of a worker pinned until it finishes.
        val stopOnCancel = job?.let { watched ->
            CoroutineScope(Dispatchers.IO).launch {
                while (watched.isActive && !finished.get()) delay(250)
                if (!finished.get()) {
                    android.util.Log.w(TAG, "cancelling yt-dlp process for $videoId")
                    cancel(videoId)
                }
            }
        }
        val watchdog = CoroutineScope(Dispatchers.IO).launch {
            delay(ATTEMPT_TIMEOUT_MS)
            if (finished.compareAndSet(false, true)) {
                timedOut.set(true)
                android.util.Log.w(TAG, "yt-dlp timed out after ${ATTEMPT_TIMEOUT_MS}ms for $videoId")
                cancel(videoId)
            }
        }
        var failure: Throwable? = null
        val response = try {
            YoutubeDL.getInstance().execute(request, videoId) { progress, _, _ ->
                if (progress >= 0f) {
                    val fraction = (progress / 100f).coerceIn(0f, 1f)
                    onProgress(fraction)
                }
            }
        } catch (cancelled: CancellationException) {
            finished.set(true)
            cancel(videoId)
            throw cancelled
        } catch (error: Throwable) {
            failure = error
            null
        } finally {
            finished.set(true)
            stopOnCancel?.cancel()
            watchdog.cancel()
        }
        if (timedOut.get()) {
            throw YtDlpFailure(
                YtDlpFailureKind.NETWORK,
                "The download took too long and was stopped — check your connection",
                failure,
            )
        }
        failure?.let { throw it }
        return response ?: throw YtDlpFailure(YtDlpFailureKind.OUTPUT, YtDlpFailureKind.OUTPUT.userMessage(null))
    }

    /**
     * Downloads YouTube/YouTube Music video with [videoId] as MP3 using yt-dlp.
     *
     * @param expectedDurationMillis the catalogue row's duration, when it had
     *   one. A run that exits non-zero after writing a complete MP3 (YouTube's
     *   HLS often drops the last fragment) is kept only when the file is long
     *   enough to be the track asked for.
     * @param onProgress reports progress from 0f to 1f.
     * @return File pointing to the completed temporary MP3 file.
     */
    suspend fun downloadMp3(
        context: Context,
        videoId: String,
        expectedDurationMillis: Long? = null,
        onProgress: (fraction: Float) -> Unit,
    ): File = withContext(Dispatchers.IO) {
        try {
            init(context)
        } catch (e: Throwable) {
            val msg = e.message ?: e.javaClass.simpleName
            throw YtDlpFailure(YtDlpFailureKind.INIT, "The downloader could not start: $msg", e)
        }

        if (!initialized) {
            val msg = lastInitError?.message ?: lastInitError?.javaClass?.simpleName ?: "initialization not complete"
            throw YtDlpFailure(YtDlpFailureKind.INIT, "The downloader could not start: $msg", lastInitError)
        }

        val tempDir = File(context.cacheDir, "ytdlp_downloads").apply { mkdirs() }
        // A URL is a legal input too; its slashes and colons are not legal in a
        // file name, so the file is named after a stable digest of it instead.
        val stem = if (videoId.startsWith("http://") || videoId.startsWith("https://")) {
            "url-" + videoId.hashCode().toUInt().toString(16)
        } else {
            videoId
        }
        val outputTemplate = "${tempDir.absolutePath}/$stem.%(ext)s"

        val url = if (videoId.startsWith("http://") || videoId.startsWith("https://")) {
            videoId
        } else {
            "https://www.youtube.com/watch?v=$videoId"
        }

        var last: YtDlpFailure? = null
        YtDlpFormatSelection.ATTEMPTS.forEachIndexed { index, attempt ->
            // A cancellation stops the blocking yt-dlp process, but the
            // coroutine has to stop before the next client is asked — a
            // retry after the listener called the download off is not a retry.
            if (!isActive) throw CancellationException("download cancelled")
            clearTemp(tempDir, stem)
            onProgress(0f)
            val label = attempt.playerClient ?: "default"
            try {
                executeYtDlp(
                    buildRequest(context, url, outputTemplate, attempt),
                    videoId,
                    onProgress,
                )
                val mp3 = findMp3(tempDir, stem)
                    ?: throw YtDlpFailure(
                        YtDlpFailureKind.OUTPUT,
                        YtDlpFailureKind.OUTPUT.userMessage(null),
                    )
                android.util.Log.i(TAG, "yt-dlp download completed for $videoId with client $label")
                Log.d(TAG, "yt-dlp download completed for $videoId with client $label")
                return@withContext mp3
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                val classified = if (failure is YtDlpFailure) failure else failureFrom(failure)
                last = classified
                android.util.Log.e(
                    TAG,
                    "yt-dlp failed for $videoId (${classified.kind}, client $label): ${classified.message}",
                    classified,
                )
                Log.w(TAG, "yt-dlp failed for $videoId (${classified.kind}): ${classified.message}")

                // yt-dlp can exit non-zero *after* it has downloaded and
                // converted the audio: YouTube's HLS segments sometimes end
                // with a missing fragment that the extractor warns about and
                // then fixes up anyway. Discarding that file used to turn a
                // complete download into "no downloadable audio". Keep it only
                // when its own duration says it is the track, never a
                // mid-download remnant.
                if (classified.kind.salvageable()) {
                    salvageMp3(tempDir, stem, expectedDurationMillis, classified.rawOutput)
                        ?.let { mp3 ->
                            android.util.Log.w(
                                TAG,
                                "yt-dlp exited with ${classified.kind} but left a complete MP3 for $videoId; keeping it",
                            )
                            Log.d(TAG, "kept the complete MP3 yt-dlp left after ${classified.kind}")
                            return@withContext mp3
                        }
                }

                val retry = YtDlpFormatSelection.shouldTryNext(classified, index)
                if (!retry) throw classified
                android.util.Log.w(TAG, "retrying $videoId with the next download strategy")
            }
        }
        // The loop either returns an MP3 or throws; this is here so the function
        // cannot fall through with a null result if that ever changes.
        throw last ?: YtDlpFailure(YtDlpFailureKind.INIT, YtDlpFailureKind.INIT.userMessage(null))
    }

    private fun YtDlpFailureKind.salvageable(): Boolean = when (this) {
        YtDlpFailureKind.INCOMPLETE,
        YtDlpFailureKind.EXTRACTOR,
        YtDlpFailureKind.NETWORK -> true
        YtDlpFailureKind.FORMAT,
        YtDlpFailureKind.SIGN_IN,
        YtDlpFailureKind.FFMPEG,
        YtDlpFailureKind.OUTPUT,
        YtDlpFailureKind.INIT -> false
    }

    /**
     * The MP3 a failed run left behind, if its duration proves it is the whole
     * track.
     *
     * [rawOutput] is the yt-dlp stderr. `[ExtractAudio]` there means the
     * download reached post-processing, which is what separates a complete
     * file with one tolerated missing fragment from a stream that stopped in
     * the middle.
     */
    private fun salvageMp3(
        tempDir: File,
        stem: String,
        expectedDurationMillis: Long?,
        rawOutput: String,
    ): File? {
        val file = findMp3(tempDir, stem) ?: return null
        val actual = durationOf(file)
        val sawExtraction = "[ExtractAudio]" in rawOutput || "100% of" in rawOutput
        if (acceptSalvagedMp3(expectedDurationMillis, actual, file.length(), sawExtraction)) {
            return file
        }
        android.util.Log.w(
            TAG,
            "not keeping ${file.name}: expected ${expectedDurationMillis ?: "unknown"}ms, got ${actual ?: "unknown"}ms, ${file.length()} bytes",
        )
        runCatching { file.delete() }
        return null
    }

    private fun durationOf(file: File): Long? = runCatching {
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(file.absolutePath)
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull()
                ?.takeIf { it > 0 }
        } finally {
            retriever.release()
        }
    }.getOrNull()

    /** The MP3 a completed run left behind, newest first, ignoring partial files. */
    private fun findMp3(tempDir: File, stem: String): File? {
        val exact = File(tempDir, "$stem.mp3")
        if (exact.isFile && exact.length() > 0L) return exact
        // The dot keeps a longer video id ("abcde") from answering for a
        // shorter one ("abc") whose download is running beside it.
        return tempDir.listFiles { _, name ->
            name.startsWith("$stem.") && name.endsWith(".mp3")
        }?.filter { it.isFile && it.length() > 0L }
            ?.maxByOrNull { it.lastModified() }
    }

    /** Removes a previous attempt's output so a stale file cannot be mistaken for this one. */
    private fun clearTemp(tempDir: File, stem: String) {
        // Only the dot-delimited names this download's template produces. A
        // bare prefix would also match a longer id ("abc-def" for "abc") and
        // delete a track downloading beside it.
        tempDir.listFiles { _, name -> name.startsWith("$stem.") }
            ?.forEach { runCatching { it.delete() } }
    }

    private fun failureFrom(failure: Throwable): YtDlpFailure {
        val raw = failure.message.orEmpty()
        val kind = classifyYtDlpFailure(raw)
        val detail = ytDlpDetail(raw)
        return YtDlpFailure(kind, kind.userMessage(detail), failure, rawOutput = raw)
    }

    /**
     * Cancels an ongoing yt-dlp download process.
     */
    fun cancel(videoId: String) {
        runCatching {
            YoutubeDL.getInstance().destroyProcessById(videoId)
        }
    }
}

/**
 * Whether an MP3 left behind by a failed yt-dlp run is the whole track.
 *
 * With a known expectation, duration is the proof: a file that stops in the
 * middle is rejected even if yt-dlp's exit code was the only thing wrong.
 * Without one, require both evidence that post-processing ran and a plausible
 * amount of audio, and never accept a file whose duration cannot be read.
 */
internal fun acceptSalvagedMp3(
    expectedDurationMs: Long?,
    actualDurationMs: Long?,
    bytes: Long,
    sawExtraction: Boolean,
): Boolean {
    if (bytes <= 0L || actualDurationMs == null || actualDurationMs <= 0L) return false
    if (expectedDurationMs != null && expectedDurationMs > 0L) {
        val tolerance = maxOf(10_000L, expectedDurationMs / 10)
        return kotlin.math.abs(actualDurationMs - expectedDurationMs) <= tolerance
    }
    return sawExtraction && bytes >= MIN_SALVAGE_BYTES
}

private const val MIN_SALVAGE_BYTES = 128L * 1024

/** Numeric version comparison for yt-dlp's `YEAR.MONTH.DAY.HHMMSS` builds. */
internal fun ytDlpVersionIsNewer(candidate: String, installed: String): Boolean {
    fun parts(value: String): List<Int> = value.trim()
        .removePrefix("v")
        .split('.', '-', '_')
        .mapNotNull { part -> part.takeWhile(Char::isDigit).toIntOrNull() }

    val left = parts(candidate)
    val right = parts(installed)
    if (left.isEmpty() || right.isEmpty()) return false
    for (index in 0 until maxOf(left.size, right.size)) {
        val a = left.getOrElse(index) { 0 }
        val b = right.getOrElse(index) { 0 }
        if (a != b) return a > b
    }
    return false
}

/** The `__version__` in a yt-dlp zipapp, without unpacking the whole thing. */
private fun readYtDlpVersion(input: InputStream): String? = runCatching {
    ZipInputStream(BufferedInputStream(input)).use { zip ->
        while (true) {
            val entry = zip.nextEntry ?: break
            if (entry.name == "yt_dlp/version.py") {
                val text = zip.readBytes().toString(Charsets.UTF_8)
                return@use Regex("""__version__\s*=\s*['"]([^'"]+)['"]""")
                    .find(text)
                    ?.groupValues
                    ?.getOrNull(1)
            }
        }
        null
    }
}.getOrNull()
