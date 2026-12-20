package com.music.wavr.desktop.audio

import com.music.wavr.desktop.CrashLog
import org.bytedeco.ffmpeg.avcodec.AVCodecContext
import org.bytedeco.ffmpeg.avcodec.AVPacket
import org.bytedeco.ffmpeg.avformat.AVFormatContext
import org.bytedeco.ffmpeg.avformat.AVIOInterruptCB
import org.bytedeco.ffmpeg.global.avutil.av_dict_free
import org.bytedeco.ffmpeg.avutil.AVChannelLayout
import org.bytedeco.ffmpeg.avutil.AVDictionary
import org.bytedeco.ffmpeg.avutil.AVFrame
import org.bytedeco.ffmpeg.global.avcodec.av_packet_alloc
import org.bytedeco.ffmpeg.global.avcodec.av_packet_free
import org.bytedeco.ffmpeg.global.avcodec.av_packet_unref
import org.bytedeco.ffmpeg.global.avcodec.avcodec_alloc_context3
import org.bytedeco.ffmpeg.global.avcodec.AVDISCARD_ALL
import org.bytedeco.ffmpeg.global.avcodec.avcodec_find_decoder
import org.bytedeco.ffmpeg.global.avcodec.avcodec_get_name
import org.bytedeco.ffmpeg.global.avcodec.avcodec_flush_buffers
import org.bytedeco.ffmpeg.global.avcodec.avcodec_free_context
import org.bytedeco.ffmpeg.global.avcodec.avcodec_open2
import org.bytedeco.ffmpeg.global.avcodec.avcodec_parameters_to_context
import org.bytedeco.ffmpeg.global.avcodec.avcodec_receive_frame
import org.bytedeco.ffmpeg.global.avcodec.avcodec_send_packet
import org.bytedeco.ffmpeg.global.avformat.AVSEEK_FLAG_BACKWARD
import org.bytedeco.ffmpeg.global.avformat.av_find_best_stream
import org.bytedeco.ffmpeg.global.avformat.av_read_frame
import org.bytedeco.ffmpeg.global.avformat.av_seek_frame
import org.bytedeco.ffmpeg.global.avformat.avformat_close_input
import org.bytedeco.ffmpeg.global.avformat.avformat_find_stream_info
import org.bytedeco.ffmpeg.global.avformat.avformat_network_init
import org.bytedeco.ffmpeg.global.avformat.avformat_open_input
import org.bytedeco.ffmpeg.global.avutil.AVERROR_EOF
import org.bytedeco.ffmpeg.global.avutil.AVMEDIA_TYPE_AUDIO
import org.bytedeco.ffmpeg.global.avutil.AV_LOG_ERROR
import org.bytedeco.ffmpeg.global.avutil.AV_NOPTS_VALUE
import org.bytedeco.ffmpeg.global.avutil.AV_SAMPLE_FMT_FLT
import org.bytedeco.ffmpeg.global.avutil.AV_SAMPLE_FMT_S16
import org.bytedeco.ffmpeg.global.avutil.AV_SAMPLE_FMT_S32
import org.bytedeco.ffmpeg.global.avutil.av_channel_layout_default
import org.bytedeco.ffmpeg.global.avutil.av_dict_get
import org.bytedeco.ffmpeg.global.avutil.av_dict_set
import org.bytedeco.ffmpeg.global.avutil.av_frame_alloc
import org.bytedeco.ffmpeg.global.avutil.av_get_bytes_per_sample
import org.bytedeco.ffmpeg.global.avutil.av_strerror
import org.bytedeco.ffmpeg.global.avutil.av_frame_free
import org.bytedeco.ffmpeg.global.avutil.av_log_set_level
import org.bytedeco.ffmpeg.global.swresample.swr_alloc_set_opts2
import org.bytedeco.ffmpeg.global.swresample.swr_convert
import org.bytedeco.ffmpeg.global.swresample.swr_free
import org.bytedeco.ffmpeg.global.swresample.swr_get_out_samples
import org.bytedeco.ffmpeg.global.swresample.swr_init
import org.bytedeco.ffmpeg.swresample.SwrContext
import org.bytedeco.ffmpeg.avfilter.AVFilterContext
import org.bytedeco.ffmpeg.avfilter.AVFilterGraph
import org.bytedeco.ffmpeg.global.avfilter.av_buffersink_get_frame
import org.bytedeco.ffmpeg.global.avfilter.av_buffersrc_add_frame
import org.bytedeco.ffmpeg.global.avfilter.avfilter_get_by_name
import org.bytedeco.ffmpeg.global.avfilter.avfilter_graph_alloc
import org.bytedeco.ffmpeg.global.avfilter.avfilter_graph_config
import org.bytedeco.ffmpeg.global.avfilter.avfilter_graph_create_filter
import org.bytedeco.ffmpeg.global.avfilter.avfilter_graph_free
import org.bytedeco.ffmpeg.global.avfilter.avfilter_graph_parse_ptr
import org.bytedeco.ffmpeg.global.avfilter.avfilter_inout_alloc
import org.bytedeco.ffmpeg.global.avutil.av_channel_layout_describe
import org.bytedeco.ffmpeg.global.avutil.av_get_sample_fmt_name
import org.bytedeco.ffmpeg.global.avutil.av_frame_unref
import org.bytedeco.javacpp.BytePointer
import org.bytedeco.javacpp.Pointer
import org.bytedeco.javacpp.PointerPointer

/**
 * Audio decoding, by way of FFmpeg, in-process: no external player, no IPC pipe, so the
 * whole class of "cannot connect to the player" failures does not exist here.
 *
 * Ported from BitChord-Desktop-Revived (GPL-3.0), DesktopAudioDecoder.kt, trimmed to
 * wavr's sources (YouTube via windowed range reads, or a local file) and wired to
 * wavr's CrashLog. Seek lands on the index point before the target and then drops
 * audio before the target, the same thing Media3 does on the phone.
 */
internal class FfmpegDecoder : SampleSource {

    private var interrupt: AVIOInterruptCB.Callback_Pointer? = null
    private var format: AVFormatContext? = null
    private var codec: AVCodecContext? = null
    private var resampler: SwrContext? = null
    private var packet: AVPacket? = null
    private var frame: AVFrame? = null

    private var streamIndex = -1
    private var streamTimeBase = 1.0
    private var outputBuffer: BytePointer? = null
    private var outputBufferSamples = 0
    private var outputPlanes: PointerPointer<BytePointer>? = null
    private var scratch = ByteArray(0)
    private var samples = FloatArray(0)

    /** Set once the container is exhausted, so the drain runs exactly once. */
    private var drained = false

    /** Live only while this decoder reads through windowed HTTP; see [open]. */
    private var windowedAvio: WindowedAvio? = null
    private val rangeSource: RangeStream? get() = windowedAvio?.source

    /** The format samples arrive in, once [open] has succeeded. */
    var outputFormat: PcmFormat = PcmFormat(44_100, 2, 4, isFloat = true)
        private set

    /** Total length, or null when the source will not say. */
    var durationUs: Long? = null
        private set

    /** Where the last decoded frame sat, for position reporting after a seek. */
    var positionUs: Long = 0L
        private set

    /** The stream's first timestamp: song position 0, which an HLS or MPEG-TS stream puts well past 0. */
    private var streamStartUs = 0L

    /** After a seek, decoded audio before this song position is dropped; see [seek]. */
    private var trimBeforeUs: Long? = null

    /** What is actually being decoded, once [open] has succeeded. */
    var measuredFormat: StreamFormatInfo? = null
        private set

    // --- fix12: in-graph audio filters -----------------------------------------
    // The same filters mpv would run (dynaudnorm, silenceremove, pan=mono),
    // run by the same FFmpeg, in-process, between decode and resample. The
    // engine's lavfi chain supplies the spec; a request is consumed on the
    // decode thread, which alone touches the graph.
    private var filterGraph: AVFilterGraph? = null
    private var filterSrc: AVFilterContext? = null
    private var filterSink: AVFilterContext? = null
    private var filterFrame: AVFrame? = null
    private var filterFlushed = false

    @Volatile private var filterRequested: String? = null
    private var appliedFilterSpec: String? = null

    /** Ask the decode thread to (re)build its filter graph; null clears it. */
    fun requestFilterSpec(spec: String?) {
        filterRequested = spec.orEmpty()
    }

    /**
     * Opens [url] (http(s) or a local file path) and prepares to decode it.
     * [windowed] reads the network a 512 KiB range at a time — required for googlevideo,
     * which 403s a whole-file request. A local file never uses it.
     */
    fun open(
        url: String,
        headers: Map<String, String> = emptyMap(),
        requested: PcmFormat,
        windowed: Boolean = false,
        cacheIdentity: String = "",
        cancelled: () -> Boolean = { false },
    ): Result<Unit> = runCatching {
        av_log_set_level(AV_LOG_ERROR)
        ensureNetwork()

        val options = AVDictionary(null)
        if (headers.isNotEmpty()) {
            // FFmpeg wants one blob with CRLF between fields, not a dictionary.
            val block = headers.entries.joinToString("") { (name, value) -> "$name: $value\r\n" }
            av_dict_set(options, "headers", block, 0)
            headers["User-Agent"]?.let { av_dict_set(options, "user_agent", it, 0) }
        }
        // A stream that stalls mid-track should be retried rather than ending the song.
        av_dict_set(options, "reconnect", "1", 0)
        av_dict_set(options, "reconnect_streamed", "1", 0)
        av_dict_set(options, "reconnect_on_network_error", "1", 0)
        av_dict_set(options, "reconnect_delay_max", "5", 0)
        av_dict_set(options, "rw_timeout", "15000000", 0)

        val opened = if (windowed) WindowedAvio(url, headers, cacheIdentity = cacheIdentity, cancelled = cancelled).also { windowedAvio = it }.formatContext
        else org.bytedeco.ffmpeg.global.avformat.avformat_alloc_context()
        // Bound FFmpeg's initial probe for single audio containers (Opus/WebM, M4A).
        opened.probesize(131_072L)
        opened.max_analyze_duration(500_000L)
        format = opened
        interrupt = object : AVIOInterruptCB.Callback_Pointer() {
            override fun call(opaque: Pointer?): Int = if (Thread.currentThread().isInterrupted || cancelled()) 1 else 0
        }
        opened.interrupt_callback().callback(interrupt)
        val status = try {
            avformat_open_input(opened, if (windowed) null as String? else url, null, options)
        } finally { av_dict_free(options) }
        if (status < 0) rangeSource?.failure?.let { throw it }
        check(status >= 0) { "could not open stream (${describe(status)})" }
        val infoStatus = avformat_find_stream_info(opened, null as AVDictionary?)
        rangeSource?.failure?.let { throw it }
        check(infoStatus >= 0) { "no stream info" }

        streamIndex = bestRendition(opened)
            ?: av_find_best_stream(opened, AVMEDIA_TYPE_AUDIO, -1, -1, null as org.bytedeco.ffmpeg.avcodec.AVCodec?, 0)
        check(streamIndex >= 0) { "no audio stream" }
        // The rest of a manifest's renditions are not fetched.
        for (i in 0 until opened.nb_streams()) {
            if (i != streamIndex) opened.streams(i).discard(AVDISCARD_ALL)
        }

        val stream = opened.streams(streamIndex)
        val timeBase = stream.time_base()
        streamTimeBase = timeBase.num().toDouble() / timeBase.den().toDouble()
        streamStartUs = stream.start_time()
            .takeIf { it != AV_NOPTS_VALUE }
            ?.let { (it * streamTimeBase * 1_000_000L).toLong() }
            ?: 0L

        val parameters = stream.codecpar()
        val decoder = avcodec_find_decoder(parameters.codec_id()) ?: error("no decoder for stream")
        val context = avcodec_alloc_context3(decoder)
        codec = context
        check(avcodec_parameters_to_context(context, parameters) >= 0) { "bad codec parameters" }
        // Lets the decoder keep frame timestamps right when it trims priming samples.
        context.pkt_timebase(timeBase)
        check(avcodec_open2(context, decoder, null as AVDictionary?) >= 0) { "decoder refused to open" }

        durationUs = when {
            opened.duration() != AV_NOPTS_VALUE && opened.duration() > 0 -> opened.duration()
            stream.duration() > 0 -> (stream.duration() * streamTimeBase * 1_000_000L).toLong()
            else -> null
        }

        outputFormat = requested.copy(sampleRate = context.sample_rate())
        measuredFormat = measure(decoder.name()?.string, context, opened)
        resampler = buildResampler(context, outputFormat)
        packet = av_packet_alloc()
        frame = av_frame_alloc()
        drained = false
    }.recoverCatching { failure ->
        val nativeFallback = windowed && rangeSource?.unsupportedRange == true
        close()
        if (nativeFallback && !cancelled() && !Thread.currentThread().isInterrupted) {
            // A large server response ignoring Range must stream through native HTTP.
            open(url, headers, requested, windowed = false, cacheIdentity = cacheIdentity, cancelled = cancelled).getOrThrow()
        } else throw failure
    }

    /**
     * The rendition to play when a container offers more than one audio stream — lossless first,
     * then the highest bitrate — or null when there is nothing to choose between.
     */
    private fun bestRendition(container: AVFormatContext): Int? {
        val audio = (0 until container.nb_streams()).filter { i ->
            val parameters = container.streams(i).codecpar()
            parameters.codec_type() == AVMEDIA_TYPE_AUDIO && avcodec_find_decoder(parameters.codec_id()) != null
        }
        if (audio.size < 2) return null
        return audio.maxWithOrNull(
            compareBy<Int> { i ->
                val name = avcodec_get_name(container.streams(i).codecpar().codec_id())?.string
                StreamFormatInfo(codec = name).isLossless
            }.thenBy { i -> renditionBitrate(container, i) },
        )
    }

    private fun renditionBitrate(container: AVFormatContext, index: Int): Long {
        val stream = container.streams(index)
        stream.codecpar().bit_rate().takeIf { it > 0 }?.let { return it }
        return av_dict_get(stream.metadata(), "variant_bitrate", null, 0)
            ?.value()?.string?.toLongOrNull() ?: 0L
    }

    /** The decoded stream's own figures. */
    private fun measure(
        codecName: String?,
        context: AVCodecContext,
        container: AVFormatContext,
    ): StreamFormatInfo {
        val channels = context.ch_layout().nb_channels().takeIf { it > 0 }
        val lossless = StreamFormatInfo(codec = codecName).isLossless
        val depth = context.bits_per_raw_sample()
            .takeIf { it > 0 }
            ?: av_get_bytes_per_sample(context.sample_fmt()).takeIf { it > 0 }?.times(8)
        val bits = context.bit_rate().takeIf { it > 0 } ?: container.bit_rate().takeIf { it > 0 }
        return StreamFormatInfo(
            codec = codecName,
            kbps = bits?.let { (it / 1_000).toInt() }?.takeIf { it > 0 },
            sampleRateHz = context.sample_rate().takeIf { it > 0 },
            bitDepth = depth?.takeIf { lossless },
            channels = channels,
        )
    }

    /** FFmpeg's own words for an AVERROR, so a failure says what it was. */
    private fun describe(status: Int): String {
        val text = ByteArray(256)
        av_strerror(status, text, text.size.toLong())
        val message = String(text, Charsets.UTF_8).substringBefore('\u0000').trim()
        return message.ifBlank { "error $status" }
    }

    private fun buildResampler(context: AVCodecContext, target: PcmFormat): SwrContext {
        val outLayout = AVChannelLayout()
        av_channel_layout_default(outLayout, target.channels)
        val swr = SwrContext(null)
        val status = swr_alloc_set_opts2(
            swr,
            outLayout,
            target.sampleFormat(),
            target.sampleRate,
            context.ch_layout(),
            context.sample_fmt(),
            context.sample_rate(),
            0,
            null,
        )
        check(status >= 0) { "could not configure resampler" }
        check(swr_init(swr) >= 0) { "resampler refused these formats" }
        return swr
    }

    /** The next block of PCM, or null at the end of the stream. */
    fun read(): ByteArray? {
        val context = codec ?: return null
        val container = format ?: return null
        val pkt = packet ?: return null
        val decoded = frame ?: return null
        refreshFilters(context)

        while (true) {
            // Whatever the decoder is already holding, before asking for more.
            val received = avcodec_receive_frame(context, decoded)
            if (received == 0) {
                val filtered = filterSink
                if (filtered != null) {
                    // Through the graph: dynaudnorm / silenceremove / pan, the same
                    // filters mpv would run, run by the same FFmpeg in-process.
                    if (av_buffersrc_add_frame(filterSrc, decoded) < 0) continue
                    val out = filterFrame ?: continue
                    while (av_buffersink_get_frame(filtered, out) >= 0) {
                        val block = convert(out)
                        av_frame_unref(out)
                        if (block != null && block.isNotEmpty()) return block
                    }
                    continue
                }
                val block = convert(decoded) ?: return null
                // Empty when the whole frame fell before a seek target; on to the next one.
                if (block.isNotEmpty()) return block
                continue
            }
            if (received == AVERROR_EOF) {
                // Flush what the graph is still holding (dynaudnorm works a window behind).
                val filtered = filterSink
                if (filtered != null && !filterFlushed) {
                    filterFlushed = true
                    av_buffersrc_add_frame(filterSrc, null as AVFrame?)
                    val out = filterFrame
                    while (out != null && av_buffersink_get_frame(filtered, out) >= 0) {
                        val block = convert(out)
                        av_frame_unref(out)
                        if (block != null && block.isNotEmpty()) return block
                    }
                }
                return null
            }
            // Every other negative means "not enough input yet".
            if (!pump(container, pkt, context)) return null
        }
    }

    // --- fix12: filter graph lifecycle (decode thread only) ----------------------

    /** Applies a pending [requestFilterSpec]: rebuilds the graph when the spec changed. */
    private fun refreshFilters(context: AVCodecContext) {
        val requested = filterRequested ?: return
        if (requested == appliedFilterSpec) return
        appliedFilterSpec = requested
        closeFilters()
        filterFlushed = false
        val spec = requested.ifBlank { null } ?: return
        runCatching { buildFilters(context, spec) }
            .onFailure {
                CrashLog.log("ffmpeg: filter graph failed ($spec): ${it.message}; playing unfiltered")
                closeFilters()
            }
    }

    private fun buildFilters(context: AVCodecContext, spec: String) {
        val graph = avfilter_graph_alloc() ?: error("avfilter_graph_alloc failed")
        val layoutName = ByteArray(128)
        av_channel_layout_describe(context.ch_layout(), layoutName, layoutName.size.toLong())
        val layout = String(layoutName, Charsets.UTF_8).substringBefore('\u0000').trim()
        val args = "time_base=1/${context.sample_rate()}:sample_rate=${context.sample_rate()}:" +
            "sample_fmt=${av_get_sample_fmt_name(context.sample_fmt())?.string ?: "fltp"}:channel_layout=$layout"
        val src = AVFilterContext()
        if (avfilter_graph_create_filter(src, avfilter_get_by_name("abuffer"), "in", args, null, graph) < 0) {
            avfilter_graph_free(graph)
            error("abuffer create failed")
        }
        val sink = AVFilterContext()
        if (avfilter_graph_create_filter(sink, avfilter_get_by_name("abuffersink"), "out", null, null, graph) < 0) {
            avfilter_graph_free(graph)
            error("abuffersink create failed")
        }
        // parse_ptr consumes both inout lists (frees them itself).
        val outputs = avfilter_inout_alloc()
        outputs.name(BytePointer("in"))
        outputs.filter_ctx(src)
        outputs.pad_idx(0)
        outputs.next(null)
        val inputs = avfilter_inout_alloc()
        inputs.name(BytePointer("out"))
        inputs.filter_ctx(sink)
        inputs.pad_idx(0)
        inputs.next(null)
        if (avfilter_graph_parse_ptr(graph, spec, inputs, outputs, null) < 0) {
            avfilter_graph_free(graph)
            error("could not parse filters")
        }
        if (avfilter_graph_config(graph, null) < 0) {
            avfilter_graph_free(graph)
            error("could not configure filters")
        }
        filterGraph = graph
        filterSrc = src
        filterSink = sink
        if (filterFrame == null) filterFrame = av_frame_alloc()
        CrashLog.log("ffmpeg: filters active: $spec")
    }

    private fun closeFilters() {
        filterGraph?.let { avfilter_graph_free(it) }
        filterGraph = null
        filterSrc = null
        filterSink = null
    }

    /** The next block as interleaved floats, or null at the end of the stream. */
    override fun readSamples(): FloatArray? {
        val block = read() ?: return null
        val count = block.size / 4
        if (samples.size < count) samples = FloatArray(count)
        for (index in 0 until count) {
            val at = index * 4
            samples[index] = Float.fromBits(
                (block[at].toInt() and 0xFF) or
                    ((block[at + 1].toInt() and 0xFF) shl 8) or
                    ((block[at + 2].toInt() and 0xFF) shl 16) or
                    (block[at + 3].toInt() shl 24),
            )
        }
        sampleCount = count
        return samples
    }

    /** How much of the array [readSamples] returned is actually this block. */
    override var sampleCount: Int = 0
        private set

    /** Feeds the decoder one more packet. */
    private fun pump(container: AVFormatContext, pkt: AVPacket, context: AVCodecContext): Boolean {
        if (drained) return false
        val read = av_read_frame(container, pkt)
        if (read < 0) {
            rangeSource?.failure?.let { throw it }
            if (read != AVERROR_EOF) throw java.io.IOException("Could not read audio: ${describe(read)}")
            avcodec_send_packet(context, null as AVPacket?)
            drained = true
            return true
        }
        if (pkt.stream_index() == streamIndex) avcodec_send_packet(context, pkt)
        av_packet_unref(pkt)
        return true
    }

    private fun convert(decoded: AVFrame): ByteArray? {
        val swr = resampler ?: return null
        val target = outputFormat
        val capacity = swr_get_out_samples(swr, decoded.nb_samples()).coerceAtLeast(decoded.nb_samples())
        ensureOutputCapacity(capacity, target)
        val planes = outputPlanes ?: return null

        val produced = swr_convert(swr, planes, capacity, decoded.data(), decoded.nb_samples())
        if (produced <= 0) return ByteArray(0)

        val stamp = decoded.best_effort_timestamp().takeIf { it != AV_NOPTS_VALUE } ?: decoded.pts()
        val frameUs = if (stamp != AV_NOPTS_VALUE) {
            (stamp * streamTimeBase * 1_000_000L).toLong() - streamStartUs
        } else {
            null
        }
        if (frameUs != null) positionUs = frameUs

        // Frames before a seek target: the demuxer landed on the index point before it.
        var skip = 0
        val trimTo = trimBeforeUs
        if (trimTo != null) {
            if (frameUs == null || trimTo - frameUs > MAX_SEEK_TRIM_US) {
                trimBeforeUs = null
            } else {
                skip = ((trimTo - frameUs) * target.sampleRate / 1_000_000L)
                    .coerceIn(0L, produced.toLong())
                    .toInt()
                if (skip < produced) trimBeforeUs = null
            }
        }
        if (skip >= produced) return ByteArray(0)

        val bytes = (produced - skip) * target.frameBytes
        if (scratch.size < bytes) scratch = ByteArray(bytes)
        val buffer = outputBuffer ?: return null
        buffer.position(skip.toLong() * target.frameBytes)
        buffer.limit(produced.toLong() * target.frameBytes)
        buffer.get(scratch, 0, bytes)
        return scratch.copyOf(bytes)
    }

    private fun ensureOutputCapacity(samples: Int, target: PcmFormat) {
        if (outputBuffer != null && samples <= outputBufferSamples) return
        outputBuffer?.deallocate()
        val bytes = samples.toLong() * target.frameBytes
        val buffer = BytePointer(bytes)
        outputBuffer = buffer
        outputBufferSamples = samples
        outputPlanes?.deallocate()
        outputPlanes = PointerPointer<BytePointer>(1L).apply { put(0L, buffer) }
    }

    /**
     * Jumps to exactly [micros], leaving the decoder with nothing stale in it.
     *
     * A backward seek lands on the index point at or before the target, routinely seconds
     * early. Decoding from the landing point and dropping everything before the target is
     * what Media3 does on the phone; playing from it would leave position and lyrics that
     * far ahead of the audio for the rest of the track.
     */
    override fun seek(micros: Long): Boolean {
        val container = format ?: return false
        val context = codec ?: return false
        val target = ((micros + streamStartUs) / 1_000_000.0 / streamTimeBase).toLong()
        if (av_seek_frame(container, streamIndex, target, AVSEEK_FLAG_BACKWARD) < 0) return false
        avcodec_flush_buffers(context)
        drained = false
        positionUs = micros
        trimBeforeUs = micros.takeIf { it > 0 }
        // dynaudnorm's gain window and silenceremove's hold state belong to the old
        // position; rebuild the graph so the filter state matches where we landed.
        val spec = appliedFilterSpec
        if (!spec.isNullOrBlank()) {
            closeFilters()
            filterFlushed = false
            runCatching { buildFilters(context, spec) }
                .onFailure { CrashLog.log("ffmpeg: filter rebuild after seek failed: ${it.message}") }
        }
        return true
    }

    override fun close() {
        closeFilters()
        filterFrame?.let { av_frame_free(it) }
        filterFrame = null
        appliedFilterSpec = null
        frame?.let { av_frame_free(it) }
        packet?.let { av_packet_free(it) }
        resampler?.let { swr_free(it) }
        codec?.let { avcodec_free_context(it) }
        format?.let { avformat_close_input(it) }
        outputBuffer?.deallocate()
        frame = null
        packet = null
        resampler = null
        codec = null
        format = null
        interrupt?.deallocate()
        interrupt = null
        outputBuffer = null
        outputPlanes = null
        outputBufferSamples = 0
        measuredFormat = null
        // Custom I/O is not freed by avformat_close_input.
        windowedAvio?.close()
        windowedAvio = null
    }

    internal companion object {
        /** Shared with any other decoder user, which needs the same one-time init. */
        fun ensureNetworkReady() = ensureNetwork()

        /** Further apart than any index point, cue or segment lands before its target. */
        const val MAX_SEEK_TRIM_US = 30_000_000L

        private var networkReady = false

        @Synchronized fun ensureNetwork() {
            if (networkReady) return
            avformat_network_init()
            networkReady = true
        }
    }
}

/** How this format is spelled in FFmpeg's own vocabulary. */
internal fun PcmFormat.sampleFormat(): Int = when {
    isFloat -> AV_SAMPLE_FMT_FLT
    bytesPerSample >= 4 -> AV_SAMPLE_FMT_S32
    else -> AV_SAMPLE_FMT_S16
}
