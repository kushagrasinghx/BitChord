package com.music.wavr.desktop.player

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asComposeImageBitmap
import com.music.bitchord.data.innertube.InnerTubeXResolver
import com.sun.jna.Callback
import com.sun.jna.Library
import com.sun.jna.Memory
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.ptr.PointerByReference
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.ImageInfo
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The desktop music-video surface: one embedded libmpv instance per app run
 * that decodes a video stream and hands its frames to Compose through mpv's
 * *software* render API (MPV_RENDER_API_TYPE_SW).
 *
 * Mirrors the Android app's design (MusicVideoPlayer): the picture plays over
 * the main player's own audio. This core is therefore always muted; the
 * composable that owns it keeps it paused, seeking and drifting in step with
 * the audio engine.
 *
 * Why the software renderer and not the OpenGL one: no GL interop with Skiko
 * to get right on three OSes, and at music-video sizes a memcpy pipeline is
 * comfortably fast enough. The GL render API can replace the [renderInto]
 * internals later without touching the rest.
 *
 * The library itself is libmpv (mpv 0.34+, the same generation as the mpv
 * binary the engine already shells out to). Discovery: [libraryDirs] in order,
 * first hit wins; absence is not an error, the host just reports video as
 * unsupported.
 *
 * Hard-won rules (each cost a debugging session — do not regress them):
 * 1. The render context must exist before any file loads, or mpv deselects
 *    the video track (vo=libmpv has no VO without it).
 * 2. Every mpv command/property write is serialized against
 *    mpv_render_context_render behind [mpvLock]: a loadfile racing render
 *    crashed libmpv with a SIGSEGV in vo/libmpv reconfig.
 * 3. Compose never blocks on mpv: the render loop lives on its own thread and
 *    publishes finished bitmaps; a per-frame blocking handoff froze the UI.
 * 4. After a seek or load, rendering pauses briefly so mpv's reconfig settles.
 */
class MpvVideoCore {

    private interface MpvLib : Library {
        fun mpv_create(): Pointer?
        fun mpv_set_option_string(ctx: Pointer, name: String, data: String): Int
        fun mpv_initialize(ctx: Pointer): Int
        fun mpv_command_string(ctx: Pointer, args: String): Int
        fun mpv_set_property_string(ctx: Pointer, name: String, data: String): Int
        fun mpv_get_property(ctx: Pointer, name: String, format: Int, data: Pointer): Int
        fun mpv_terminate_destroy(ctx: Pointer)
        fun mpv_render_context_create(res: PointerByReference, mpv: Pointer, params: Pointer): Int
        fun mpv_render_context_set_update_callback(ctx: Pointer, callback: UpdateFn, cbCtx: Pointer?)
        fun mpv_render_context_update(ctx: Pointer): Long
        fun mpv_render_context_render(ctx: Pointer, params: Pointer): Int
        fun mpv_render_context_free(ctx: Pointer)

        fun interface UpdateFn : Callback {
            fun invoke(cbCtx: Pointer?)
        }
    }

    private val dirty = AtomicBoolean(false)

    // Held for the GC: mpv calls back into this from its own threads.
    private val updateCallback = MpvLib.UpdateFn { dirty.set(true) }

    /**
     * Guards every mpv handle/render call; see rule 2 above. mpv_get_property
     * is documented thread-safe and stays lock-free.
     */
    private val mpvLock = Any()
    private var renderLoopThread: Thread? = null

    private var lib: MpvLib? = null
    private var mpv: Pointer? = null
    private var renderCtx: Pointer? = null

    private var frameBuffer: Memory? = null
    private var bufferW = 0
    private var bufferH = 0

    /** The loaded stream's own aspect (w/h), or 0 while unknown. */
    @Volatile var streamAspect: Float = 0f
        private set

    /** Set once the first real frame has been rendered for the current load. */
    @Volatile var renderedFrame: Boolean = false
        private set

    /** The video this core most recently loaded; null until one loads. */
    @Volatile var loadedVideoId: String? = null
        private set

    @Volatile private var closed = false

    @Volatile private var skipRenderUntil = 0L

    /** The newest decoded frame, written on the render thread; Compose just reads it. */
    private val _latestFrame = androidx.compose.runtime.mutableStateOf<ImageBitmap?>(null)
    val latestFrame: androidx.compose.runtime.State<ImageBitmap?> = _latestFrame

    @Volatile private var targetW = 0
    @Volatile private var targetH = 0

    val ready: Boolean get() = mpv != null && !closed

    /** The panel tells the core what size to render at. */
    fun setTargetSize(width: Int, height: Int) {
        targetW = width
        targetH = height
    }

    /** Idempotent. Returns false when libmpv cannot be found or started. */
    fun init(): Boolean {
        if (mpv != null) return true
        if (closed) return false
        val loaded = runCatching {
            val dirs = libraryDirs()
            val previous = System.getProperty("jna.library.path").orEmpty()
            val merged = (dirs + previous.split(File.pathSeparator).filter { it.isNotBlank() })
                .distinct()
                .joinToString(File.pathSeparator)
            System.setProperty("jna.library.path", merged)
            Native.load("mpv", MpvLib::class.java, emptyMap<String, Any>())
        }.getOrElse {
            return false
        }
        val handle = loaded.mpv_create() ?: return false
        fun opt(name: String, value: String) {
            val rc = loaded.mpv_set_option_string(handle, name, value)
        }
        // vo=libmpv: frames go to the render API, no window of its own.
        opt("vo", "libmpv")
        opt("hwdec", "no")
        opt("ao", "null")
        opt("audio-display", "no")
        opt("keep-open", "yes")
        opt("idle", "yes")
        opt("cache", "yes")
        opt("demuxer-max-bytes", "64MiB")
        // The picture never makes its own sound; the audio engine owns sound.
        opt("volume", "0")
        opt("aid", "no")
        System.getenv("WAVR_MPV_VIDEO_LOG")?.takeIf { it.isNotBlank() }?.let {
            opt("log-file", it)
            opt("msg-level", "all=info")
        }
        val initRc = loaded.mpv_initialize(handle)
        if (initRc < 0) {
            loaded.mpv_terminate_destroy(handle)
            return false
        }
        lib = loaded
        mpv = handle
        // Rule 1: the render context exists before any file loads.
        synchronized(mpvLock) { ensureRenderCtx(loaded) }
        startRenderLoop(loaded)
        return true
    }

    /**
     * The video-only stream for [videoId], resolved the app's own way
     * ([InnerTubeXResolver.extractVideo]); a local file path plays directly,
     * which is how the sandbox demo loads a clip while YouTube is unreachable.
     */
    suspend fun load(videoId: String, localPath: String?, capHeight: Int = 720): Boolean =
        withContext(Dispatchers.IO) {
            if (!init()) return@withContext false
            renderedFrame = false
            streamAspect = 0f
            loadedVideoId = null
            val local = localPath?.takeIf { File(it).isFile }
            val url: String
            val headers: Map<String, String>
            if (local != null) {
                url = local
                headers = emptyMap()
            } else {
                // A prefetched stream wins, so the switch tap does not pay for
                // the resolve; a fresh one is kept for the next ask.
                val stream = cachedStream(videoId, capHeight) ?: runCatching {
                    InnerTubeXResolver.extractVideo(videoId, capHeight)
                }.getOrElse {
                    return@withContext false
                }?.also { rememberStream(videoId, it, capHeight) }
                    ?: return@withContext false
                // A catalogue track's "video" is its cover held still: nothing
                // to show, and never asked again.
                if (!isRealVideo(stream.aspect)) {
                    noPicture += videoId
                    return@withContext false
                }
                url = stream.url
                headers = stream.headers
                streamAspect = stream.aspect
            }
            val l = lib ?: return@withContext false
            val h = mpv ?: return@withContext false
            // Rule 2: serialized against the render loop.
            val ok = synchronized(mpvLock) {
                headers["User-Agent"]?.let { l.mpv_set_property_string(h, "user-agent", it) }
                val extra = headers.entries
                    .filterNot { it.key.equals("User-Agent", ignoreCase = true) }
                    .joinToString(",") { "\"${it.key}: ${it.value}\"" }
                if (extra.isNotBlank()) {
                    l.mpv_command_string(h, "set http-header-fields $extra")
                }
                val rc = l.mpv_command_string(h, "loadfile \"$url\" replace")
                skipRenderUntil = System.currentTimeMillis() + 250
                rc >= 0
            }
            if (!ok) return@withContext false
            loadedVideoId = videoId
            true
        }

    fun setPaused(paused: Boolean) {
        val l = lib ?: return
        val h = mpv ?: return
        synchronized(mpvLock) {
            l.mpv_set_property_string(h, "pause", if (paused) "yes" else "no")
        }
    }

    fun seekToSeconds(seconds: Double) {
        val l = lib ?: return
        val h = mpv ?: return
        synchronized(mpvLock) {
            l.mpv_set_property_string(h, "time-pos", "%.3f".format(java.util.Locale.US, seconds))
            // Rule 4: let the seek's reconfig settle before the next render.
            skipRenderUntil = System.currentTimeMillis() + 250
        }
    }

    /**
     * Playback rate, for the drift nudge: a small offset is caught up (or
     * waited out) over about a second at a few percent rather than with a
     * seek. The core is muted, so the rate touches only the picture.
     */
    fun setSpeed(speed: Float) {
        val l = lib ?: return
        val h = mpv ?: return
        synchronized(mpvLock) {
            l.mpv_set_property_string(h, "speed", "%.3f".format(java.util.Locale.US, speed))
        }
    }

    /** True while mpv is starved on the network (its own `paused-for-cache`). */
    fun buffering(): Boolean = getFlag("paused-for-cache")

    fun positionSeconds(): Double = getDouble("time-pos")
    fun durationSeconds(): Double = getDouble("duration")

    private fun getFlag(name: String): Boolean {
        val l = lib ?: return false
        val h = mpv ?: return false
        val mem = Memory(4)
        return if (l.mpv_get_property(h, name, MPV_FORMAT_FLAG, mem) == 0) mem.getInt(0) != 0 else false
    }

    private fun getDouble(name: String): Double {
        val l = lib ?: return 0.0
        val h = mpv ?: return 0.0
        val mem = Memory(8)
        return if (l.mpv_get_property(h, name, MPV_FORMAT_DOUBLE, mem) == 0) {
            mem.getDouble(0)
        } else {
            0.0
        }
    }

    /**
     * Rule 3: the render loop lives entirely on its own thread — waits for
     * mpv to signal a new frame, renders it, publishes the finished bitmap.
     */
    private fun startRenderLoop(l: MpvLib) {
        if (renderLoopThread != null) return
        renderLoopThread = Thread {
            while (!closed) {
                val ctx = renderCtx
                val w = targetW
                val h = targetH
                if (ctx == null || w <= 0 || h <= 0) {
                    Thread.sleep(50)
                    continue
                }
                if (System.currentTimeMillis() < skipRenderUntil) {
                    Thread.sleep(30)
                    continue
                }
                val bmp = synchronized(mpvLock) {
                    val updated =
                        ((l.mpv_render_context_update(ctx) and MPV_RENDER_UPDATE_FRAME) != 0L) ||
                            dirty.getAndSet(false)
                    if (updated) renderInto(l, ctx, w, h) else null
                }
                if (bmp != null) {
                    _latestFrame.value = bmp
                } else {
                    Thread.sleep(8)
                }
            }
        }.apply {
            name = "wavr-video-core"
            isDaemon = true
            start()
        }
    }

    private var renderFailCount = 0

    private fun renderInto(l: MpvLib, ctx: Pointer, width: Int, height: Int): ImageBitmap? {
        val w = width.coerceAtMost(MAX_RENDER_WIDTH)
        val h = (w.toLong() * height / width).toInt().coerceAtLeast(2)
        if (w != bufferW || h != bufferH) {
            frameBuffer = Memory(w.toLong() * h * 4)
            bufferW = w
            bufferH = h
        }
        val size = Memory(8)
        size.setInt(0, w)
        size.setInt(4, h)
        val stride = Memory(8)
        stride.setLong(0, w.toLong() * 4)
        val format = Memory(5)
        format.setString(0, "rgb0")
        val block = Memory(4) // BLOCK_FOR_TARGET_TIME = 0: never sleep in render
        val params = Memory(16L * 6)
        fun put(i: Int, type: Int, data: Pointer) {
            params.setInt(16L * i, type)
            params.setPointer(16L * i + 8, data)
        }
        put(0, MPV_RENDER_PARAM_SW_SIZE, size)
        put(1, MPV_RENDER_PARAM_SW_FORMAT, format)
        put(2, MPV_RENDER_PARAM_SW_STRIDE, stride)
        put(3, MPV_RENDER_PARAM_SW_POINTER, frameBuffer!!)
        put(4, MPV_RENDER_PARAM_BLOCK_FOR_TARGET_TIME, block)
        // Memory zero-fills: the INVALID terminator is already in place.
        // (Never pass JNA's Pointer.NULL to a non-null Kotlin parameter —
        // it is literally null and crashes the call.)
        val rc = l.mpv_render_context_render(ctx, params)
        if (rc < 0) {
            return null
        }
        val bytes = frameBuffer!!.getByteArray(0, w * h * 4)
        val bitmap = Bitmap()
        bitmap.allocPixels(ImageInfo(w, h, ColorType.RGBA_8888, ColorAlphaType.OPAQUE))
        bitmap.installPixels(bytes)
        if (!renderedFrame) {
            renderedFrame = true
        }
        if (streamAspect <= 0f) {
            val aspect = getDouble("video-params/aspect")
            if (aspect > 0) streamAspect = aspect.toFloat()
        }
        return bitmap.asComposeImageBitmap()
    }

    private fun ensureRenderCtx(l: MpvLib): Pointer? {
        renderCtx?.let { return it }
        val h = mpv ?: return null
        val apiType = Memory(3)
        apiType.setString(0, "sw")
        val params = Memory(16L * 2)
        params.setInt(0, MPV_RENDER_PARAM_API_TYPE)
        params.setPointer(8, apiType)
        params.setInt(16, MPV_RENDER_PARAM_INVALID)
        params.setPointer(16L + 8, Pointer.NULL)
        val ref = PointerByReference()
        if (l.mpv_render_context_create(ref, h, params) < 0) {
            return null
        }
        val ctx = ref.value
        l.mpv_render_context_set_update_callback(ctx, updateCallback, null)
        renderCtx = ctx
        return ctx
    }

    fun close() {
        if (closed) return
        closed = true
        runCatching { renderLoopThread?.join(500) }
        synchronized(mpvLock) {
            val l = lib
            renderCtx?.let { l?.mpv_render_context_free(it) }
            mpv?.let { l?.mpv_terminate_destroy(it) }
            renderCtx = null
            mpv = null
        }
    }

    companion object {
        private const val MPV_FORMAT_DOUBLE = 5
        private const val MPV_FORMAT_FLAG = 1
        private const val MPV_RENDER_PARAM_INVALID = 0
        private const val MPV_RENDER_PARAM_API_TYPE = 1
        private const val MPV_RENDER_PARAM_BLOCK_FOR_TARGET_TIME = 12
        private const val MPV_RENDER_PARAM_SW_SIZE = 17
        private const val MPV_RENDER_PARAM_SW_FORMAT = 18
        private const val MPV_RENDER_PARAM_SW_STRIDE = 19
        private const val MPV_RENDER_PARAM_SW_POINTER = 20
        private const val MPV_RENDER_UPDATE_FRAME = 1L
        private const val MAX_RENDER_WIDTH = 1280

        /**
         * Narrower than this is a cover held still, not a picture worth showing:
         * the same rule the Android player uses before it offers the switch.
         */
        const val MIN_VIDEO_ASPECT = 1.2f

        /** A googlevideo URL lives about six hours; a resolved stream is reused well inside that. */
        private const val STREAM_TTL_MS = 60 * 60 * 1000L

        /** Resolved streams by video id: the stream, the height cap it was minted for, and when. */
        private class CachedStream(
            val stream: InnerTubeXResolver.VideoStream,
            val cap: Int,
            val at: Long,
        )

        private val streams = LinkedHashMap<String, CachedStream>()

        /** Tracks whose only "video" is a cover held still; never resolved twice. */
        private val noPicture = java.util.Collections.synchronizedSet(mutableSetOf<String>())

        private val prefetchScope = kotlinx.coroutines.CoroutineScope(
            kotlinx.coroutines.SupervisorJob() + Dispatchers.IO,
        )

        /** Whether a resolved stream is a real picture rather than a still cover. */
        internal fun isRealVideo(aspect: Float): Boolean = aspect >= MIN_VIDEO_ASPECT

        internal fun cachedStream(videoId: String, cap: Int): InnerTubeXResolver.VideoStream? {
            val hit = synchronized(streams) { streams[videoId] } ?: return null
            if (hit.cap != cap || System.currentTimeMillis() - hit.at > STREAM_TTL_MS) {
                synchronized(streams) { streams.remove(videoId) }
                return null
            }
            return hit.stream
        }

        internal fun rememberStream(videoId: String, stream: InnerTubeXResolver.VideoStream, cap: Int) {
            synchronized(streams) {
                streams[videoId] = CachedStream(stream, cap, System.currentTimeMillis())
                while (streams.size > 8) streams.remove(streams.keys.first())
            }
        }

        /** Whether [videoId] was already found to have no picture at all. */
        internal fun knownPictureless(videoId: String): Boolean = videoId in noPicture

        /**
         * Asks for [videoId]'s picture before any surface wants it — the track
         * has started and the Audio/Video switch may be tapped — so pressing it
         * finds the stream already in hand. Resolution only: no decoder opens
         * and no media flows until the listener actually switches.
         */
        fun prefetch(videoId: String, capHeight: Int = 720) {
            if (videoId.isBlank() || knownPictureless(videoId)) return
            if (cachedStream(videoId, capHeight) != null) return
            prefetchScope.launch { hasPicture(videoId, capHeight) }
        }

        private val _pictures = kotlinx.coroutines.flow.MutableStateFlow<Map<String, Boolean>>(emptyMap())

        /**
         * Every track's answered video check: true when a real video exists (the
         * switch may be offered), false when its only "video" is a still cover or
         * nothing resolved. A missing key means nobody has asked yet.
         */
        val pictures: kotlinx.coroutines.flow.StateFlow<Map<String, Boolean>> = _pictures

        /**
         * Whether [videoId] has a real picture to show: its stream resolves and
         * is not a cover held still. Asked before the switch is offered, so a
         * track whose only "video" is nothing to watch shows no switch rather
         * than one that loads forever. The stream it finds is kept for [prefetch].
         */
        suspend fun hasPicture(videoId: String, capHeight: Int = 720): Boolean {
            if (videoId.isBlank()) return false
            if (knownPictureless(videoId)) {
                publishPicture(videoId, false)
                return false
            }
            val stream = cachedStream(videoId, capHeight) ?: runCatching {
                InnerTubeXResolver.extractVideo(videoId, capHeight)
            }.getOrNull()?.also { rememberStream(videoId, it, capHeight) }
            val ok = stream != null && isRealVideo(stream.aspect)
            if (!ok) noPicture += videoId
            publishPicture(videoId, ok)
            return ok
        }

        private fun publishPicture(videoId: String, ok: Boolean) {
            if (_pictures.value[videoId] != ok) {
                _pictures.value = _pictures.value + (videoId to ok)
            }
        }

        /** One core for the whole app; the surface reuses it across songs. */
        val shared: MpvVideoCore by lazy { MpvVideoCore() }

        fun supported(): Boolean = shared.init()

        private fun libraryDirs(): List<String> = buildList {
            System.getenv("WAVR_MPV_LIB_DIR")?.takeIf { it.isNotBlank() }?.let { add(it) }
            // macOS (Homebrew), then the usual Linux homes for libmpv.
            add("/opt/homebrew/lib")
            add("/usr/local/lib")
            add("/usr/lib/x86_64-linux-gnu")
            add("/usr/lib")
        }
    }
}
