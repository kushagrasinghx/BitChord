/*
 * ac3enc_core.c - Minimal static FFmpeg AC-3 encoder (ac3_fixed) +
 * libswresample + optional libavfilter af_surround upmix + live channel
 * gains/trims and -1 dBFS feed-forward peak limiter.
 */
#include "ac3enc_core.h"

#include <math.h>
#include <pthread.h>
#include <stdarg.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#ifdef __ANDROID__
#include <android/log.h>
#define TAG "ac3enc"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, TAG, __VA_ARGS__)
#else
#define LOGI(fmt, ...) fprintf(stderr, "[ac3enc INFO] " fmt "\n", ##__VA_ARGS__)
#define LOGE(fmt, ...) fprintf(stderr, "[ac3enc ERR] " fmt "\n", ##__VA_ARGS__)
#endif

#include <libavcodec/avcodec.h>
#include <libavfilter/avfilter.h>
#include <libavfilter/buffersink.h>
#include <libavfilter/buffersrc.h>
#include <libavutil/channel_layout.h>
#include <libavutil/opt.h>
#include <libswresample/swresample.h>

#define AC3_FRAME_SAMPLES 1536
#define AC3_LIMITER_CEILING 0.891f
#define AC3_LIMITER_RELEASE_S 0.06f

struct Ac3Enc {
    const AVCodec *codec;
    AVCodecContext *ctx;
    AVFrame *frame;
    AVPacket *pkt;
    SwrContext *swr;
    AVChannelLayout inLayout;
    AVChannelLayout outLayout;
    enum AVSampleFormat swrInFmt;
    int inEncoding;
    int inSampleRate;
    int inChannels;
    int inBytesPerSample;
    int outSampleRate;
    int outChannels;
    int bitRate;
    int upmixMode;
    int frameSize;

    /* Optional libavfilter af_surround graph (for PRO_LOGIC_MOVIE / PRO_LOGIC_MUSIC) */
    AVFilterGraph *filterGraph;
    AVFilterContext *abufferCtx;
    AVFilterContext *abuffersinkCtx;
    AVFrame *inFilterFrame;
    int inFilterFrameCap;
    AVFrame *outFilterFrame;
    int64_t filterPts;
    SwrContext *swrOut;
    AVChannelLayout swrOutSrcLayout;
    enum AVSampleFormat swrOutSrcFmt;
    int swrOutSrcRate;

    /* Planar S32 FIFO feeding ac3_fixed */
    int32_t *fifo;
    int fifoCap;
    int fifoSamples;

    uint8_t *stageBuf;
    size_t stageCap;

    pthread_mutex_t gainLock;
    float gainGroups[4]; /* [front, center, surround, lfe] */
    float limEnv;
    float limReleaseCoef;
};

static int uses_filter_upmix(int mode) {
    return mode == AC3_UPMIX_PRO_LOGIC_MOVIE || mode == AC3_UPMIX_PRO_LOGIC_MUSIC;
}

static void set_ac3_out_layout(AVChannelLayout *layout, int channels) {
    uint64_t mask;
    switch (channels) {
        case 1:  mask = AV_CH_LAYOUT_MONO; break;
        case 2:  mask = AV_CH_LAYOUT_STEREO; break;
        case 3:  mask = AV_CH_LAYOUT_SURROUND; break;
        case 4:  mask = AV_CH_LAYOUT_QUAD; break;
        case 5:  mask = AV_CH_LAYOUT_5POINT0_BACK; break;
        case 6:
        default: mask = AV_CH_LAYOUT_5POINT1_BACK; break;
    }
    av_channel_layout_uninit(layout);
    av_channel_layout_from_mask(layout, mask);
}

static int ac3enc_open_codec(Ac3Enc *e) {
    if (e->ctx) avcodec_free_context(&e->ctx);
    e->ctx = avcodec_alloc_context3(e->codec);
    if (!e->ctx) return -1;
    e->ctx->sample_rate = e->outSampleRate;
    e->ctx->bit_rate = e->bitRate;
    av_channel_layout_copy(&e->ctx->ch_layout, &e->outLayout);
    e->ctx->sample_fmt = AV_SAMPLE_FMT_S32P; /* ac3_fixed requires planar S32 */
    int open_ret = avcodec_open2(e->ctx, e->codec, NULL);
    if (open_ret < 0) {
        LOGE("avcodec_open2 failed err=%d (rate=%d ch=%d br=%d codec=%s)",
             open_ret, e->outSampleRate, e->outChannels, e->bitRate, e->codec->name);
        return open_ret;
    }
    return 0;
}

static int configure_music_matrix(SwrContext *swr, int inChannels) {
    /*
     * Output layout is AV_CH_LAYOUT_5POINT1_BACK: [FL, FR, FC, LFE, BL, BR].
     * All-channel stereo matrix for energetic music playback without filter overhead.
     */
    double m[12];
    memset(m, 0, sizeof(m));
    if (inChannels == 1) {
        double mono[6] = { 0.7071, 0.7071, 1.0, 0.5, 0.6, 0.6 };
        return swr_set_matrix(swr, mono, 1);
    }
    /* FL, FR */
    m[0 * 2 + 0] = 1.0;    m[0 * 2 + 1] = 0.0;
    m[1 * 2 + 0] = 0.0;    m[1 * 2 + 1] = 1.0;
    /* FC (-3 dB stereo sum), LFE (-6 dB bass sum) */
    m[2 * 2 + 0] = 0.7071; m[2 * 2 + 1] = 0.7071;
    m[3 * 2 + 0] = 0.5;    m[3 * 2 + 1] = 0.5;
    /* BL, BR (slight attenuation vs fronts so stage stays forward) */
    m[4 * 2 + 0] = 0.85;   m[4 * 2 + 1] = 0.0;
    m[5 * 2 + 0] = 0.0;    m[5 * 2 + 1] = 0.85;
    return swr_set_matrix(swr, m, 2);
}

static int ac3enc_init_swr(Ac3Enc *e) {
    if (e->swr) swr_free(&e->swr);

    AVChannelLayout swrTargetLayout;
    memset(&swrTargetLayout, 0, sizeof(swrTargetLayout));
    enum AVSampleFormat swrTargetFmt;

    if (uses_filter_upmix(e->upmixMode)) {
        av_channel_layout_from_mask(&swrTargetLayout, AV_CH_LAYOUT_STEREO);
        swrTargetFmt = AV_SAMPLE_FMT_FLTP;
    } else {
        av_channel_layout_copy(&swrTargetLayout, &e->outLayout);
        swrTargetFmt = AV_SAMPLE_FMT_S32P;
    }

    int ret = swr_alloc_set_opts2(
        &e->swr,
        &swrTargetLayout, swrTargetFmt, e->outSampleRate,
        &e->inLayout, e->swrInFmt, e->inSampleRate,
        0, NULL);
    av_channel_layout_uninit(&swrTargetLayout);
    if (ret < 0 || !e->swr) {
        LOGE("swr_alloc_set_opts2 failed err=%d", ret);
        return -1;
    }

    if (e->upmixMode == AC3_UPMIX_MUSIC_MATRIX && e->outChannels == 6 && e->inChannels <= 2) {
        ret = configure_music_matrix(e->swr, e->inChannels);
        if (ret < 0) {
            LOGE("swr_set_matrix failed err=%d", ret);
            swr_free(&e->swr);
            return ret;
        }
    }

    ret = swr_init(e->swr);
    if (ret < 0) {
        LOGE("swr_init failed err=%d", ret);
        swr_free(&e->swr);
        return ret;
    }
    return 0;
}

static void free_filter_graph(Ac3Enc *e) {
    if (e->filterGraph) {
        avfilter_graph_free(&e->filterGraph);
    }
    e->abufferCtx = NULL;
    e->abuffersinkCtx = NULL;
    if (e->swrOut) swr_free(&e->swrOut);
    e->swrOutSrcFmt = AV_SAMPLE_FMT_NONE;
    e->swrOutSrcRate = 0;
    av_channel_layout_uninit(&e->swrOutSrcLayout);
    e->filterPts = 0;
}

static int ac3enc_init_filter_graph(Ac3Enc *e) {
    free_filter_graph(e);
    if (!uses_filter_upmix(e->upmixMode)) return 0;

    const AVFilter *abuffer = avfilter_get_by_name("abuffer");
    const AVFilter *surround = avfilter_get_by_name("surround");
    const AVFilter *abuffersink = avfilter_get_by_name("abuffersink");
    if (!abuffer || !surround || !abuffersink) {
        LOGE("missing libavfilter filters (abuffer=%p surround=%p abuffersink=%p)",
             abuffer, surround, abuffersink);
        return -1;
    }

    e->filterGraph = avfilter_graph_alloc();
    if (!e->filterGraph) return -1;

    char srcArgs[256];
    snprintf(srcArgs, sizeof(srcArgs),
             "time_base=1/%d:sample_rate=%d:sample_fmt=fltp:channel_layout=stereo",
             e->outSampleRate, e->outSampleRate);
    int ret = avfilter_graph_create_filter(&e->abufferCtx, abuffer, "in", srcArgs, NULL, e->filterGraph);
    if (ret < 0) {
        LOGE("abuffer create failed err=%d args=%s", ret, srcArgs);
        free_filter_graph(e);
        return ret;
    }

    const char *surArgs = (e->upmixMode == AC3_UPMIX_PRO_LOGIC_MOVIE)
        ? "chl_out=5.1:angle=90:focus=0.5:fc_out=1.15:fl_out=1.0:fr_out=1.0:sl_out=1.0:sr_out=1.0:lfe_out=1.0:lfe_low=128:lfe_high=256:smooth=0.25:win_size=2048"
        : "chl_out=5.1:angle=120:focus=0.15:fc_out=0.70:fl_out=1.0:fr_out=1.0:sl_out=0.85:sr_out=0.85:lfe_out=0.90:lfe_low=100:lfe_high=200:smooth=0.45:win_size=2048";

    AVFilterContext *surroundCtx = NULL;
    ret = avfilter_graph_create_filter(&surroundCtx, surround, "surround", surArgs, NULL, e->filterGraph);
    if (ret < 0) {
        LOGE("surround create failed err=%d args=%s", ret, surArgs);
        free_filter_graph(e);
        return ret;
    }

    ret = avfilter_graph_create_filter(&e->abuffersinkCtx, abuffersink, "out", NULL, NULL, e->filterGraph);
    if (ret < 0) {
        LOGE("abuffersink create failed err=%d", ret);
        free_filter_graph(e);
        return ret;
    }

    if ((ret = avfilter_link(e->abufferCtx, 0, surroundCtx, 0)) < 0 ||
        (ret = avfilter_link(surroundCtx, 0, e->abuffersinkCtx, 0)) < 0 ||
        (ret = avfilter_graph_config(e->filterGraph, NULL)) < 0) {
        LOGE("filter graph link/config failed err=%d", ret);
        free_filter_graph(e);
        return ret;
    }

    return 0;
}

static int ensure_swr_out(Ac3Enc *e, const AVFrame *f) {
    if (e->swrOut &&
        e->swrOutSrcFmt == (enum AVSampleFormat)f->format &&
        e->swrOutSrcRate == f->sample_rate &&
        av_channel_layout_compare(&e->swrOutSrcLayout, &f->ch_layout) == 0) {
        return 0;
    }
    if (e->swrOut) swr_free(&e->swrOut);
    av_channel_layout_uninit(&e->swrOutSrcLayout);
    av_channel_layout_copy(&e->swrOutSrcLayout, &f->ch_layout);
    e->swrOutSrcFmt = (enum AVSampleFormat)f->format;
    e->swrOutSrcRate = f->sample_rate;

    int ret = swr_alloc_set_opts2(
        &e->swrOut,
        &e->outLayout, AV_SAMPLE_FMT_S32P, e->outSampleRate,
        &f->ch_layout, (enum AVSampleFormat)f->format, f->sample_rate,
        0, NULL);
    if (ret < 0 || !e->swrOut || swr_init(e->swrOut) < 0) {
        if (e->swrOut) swr_free(&e->swrOut);
        LOGE("swrOut init failed ret=%d", ret);
        return -1;
    }
    return 0;
}

static void ac3enc_av_log_cb(void *avcl, int level, const char *fmt, va_list vl) {
    (void)avcl;
    if (level > AV_LOG_WARNING) return;
    char line[1024];
    vsnprintf(line, sizeof(line), fmt, vl);
#ifdef __ANDROID__
    __android_log_print(level <= AV_LOG_ERROR ? ANDROID_LOG_ERROR : ANDROID_LOG_WARN,
                        "ffmpeg", "%s", line);
#else
    fprintf(stderr, "[ffmpeg %s] %s", level <= AV_LOG_ERROR ? "ERR" : "WARN", line);
#endif
}

static int grow_fifo(Ac3Enc *e, int needed) {
    if (needed <= e->fifoCap) return 0;
    int newCap = e->fifoCap > 0 ? e->fifoCap : AC3_FRAME_SAMPLES;
    while (newCap < needed) newCap *= 2;
    int32_t *nf = (int32_t *)malloc((size_t)newCap * (size_t)e->outChannels * sizeof(int32_t));
    if (!nf) return -1;
    for (int c = 0; c < e->outChannels; c++) {
        memcpy(nf + (size_t)c * (size_t)newCap,
               e->fifo + (size_t)c * (size_t)e->fifoCap,
               (size_t)e->fifoSamples * sizeof(int32_t));
    }
    free(e->fifo);
    e->fifo = nf;
    e->fifoCap = newCap;
    return 0;
}

static int ensure_in_filter_frame(Ac3Enc *e, int neededSamples) {
    if (!e->inFilterFrame) {
        e->inFilterFrame = av_frame_alloc();
        if (!e->inFilterFrame) return -1;
    }
    if (e->inFilterFrameCap < neededSamples) {
        int newCap = e->inFilterFrameCap > 0 ? e->inFilterFrameCap : 2048;
        while (newCap < neededSamples) newCap *= 2;
        av_frame_unref(e->inFilterFrame);
        e->inFilterFrame->format = AV_SAMPLE_FMT_FLTP;
        e->inFilterFrame->sample_rate = e->outSampleRate;
        av_channel_layout_from_mask(&e->inFilterFrame->ch_layout, AV_CH_LAYOUT_STEREO);
        e->inFilterFrame->nb_samples = newCap;
        if (av_frame_get_buffer(e->inFilterFrame, 0) < 0) return -1;
        e->inFilterFrameCap = newCap;
    } else if (av_frame_make_writable(e->inFilterFrame) < 0) {
        return -1;
    }
    return 0;
}

static int append_packet(uint8_t **out, size_t *written, size_t *outCap, const uint8_t *data, size_t size) {
    if (*written + size > *outCap) {
        size_t newCap = *outCap > 0 ? *outCap : 8192;
        while (newCap < *written + size) newCap *= 2;
        uint8_t *nb = (uint8_t *)realloc(*out, newCap);
        if (!nb) return -1;
        *out = nb;
        *outCap = newCap;
    }
    memcpy(*out + *written, data, size);
    *written += size;
    return 0;
}

static void resolve_channel_gains(int outChannels, const float g[4], float chGains[6]) {
    for (int i = 0; i < 6; i++) chGains[i] = 1.0f;
    switch (outChannels) {
        case 1: chGains[0] = g[0]; break;
        case 2: chGains[0] = g[0]; chGains[1] = g[0]; break;
        case 3: chGains[0] = g[0]; chGains[1] = g[0]; chGains[2] = g[1]; break;
        case 4: chGains[0] = g[0]; chGains[1] = g[0]; chGains[2] = g[2]; chGains[3] = g[2]; break;
        case 5: chGains[0] = g[0]; chGains[1] = g[0]; chGains[2] = g[1]; chGains[3] = g[2]; chGains[4] = g[2]; break;
        case 6:
        default:
            chGains[0] = g[0]; chGains[1] = g[0];
            chGains[2] = g[1]; chGains[3] = g[3];
            chGains[4] = g[2]; chGains[5] = g[2];
            break;
    }
}

static void apply_gains_and_limiter(Ac3Enc *e) {
    float g[4];
    pthread_mutex_lock(&e->gainLock);
    memcpy(g, e->gainGroups, sizeof(g));
    pthread_mutex_unlock(&e->gainLock);

    float chGains[6];
    resolve_channel_gains(e->outChannels, g, chGains);

    int needDsp = 0;
    for (int c = 0; c < e->outChannels; c++) {
        if (fabsf(chGains[c] - 1.0f) > 1e-4f) {
            needDsp = 1;
            break;
        }
    }
    if (!needDsp) {
        e->limEnv = 1.0f;
        return;
    }

    int32_t *planes[6];
    for (int c = 0; c < e->outChannels; c++) {
        planes[c] = (int32_t *)e->frame->data[c];
    }
    float env = e->limEnv;
    const float rel = e->limReleaseCoef;
    const int n = e->frameSize;
    const int chCount = e->outChannels;

    for (int i = 0; i < n; i++) {
        float scaled[6];
        float peak = 0.0f;
        for (int c = 0; c < chCount; c++) {
            float v = ((float)planes[c][i] * (1.0f / 2147483648.0f)) * chGains[c];
            scaled[c] = v;
            float av = fabsf(v);
            if (av > peak) peak = av;
        }
        float target = (peak > AC3_LIMITER_CEILING) ? (AC3_LIMITER_CEILING / peak) : 1.0f;
        if (target < env) {
            env = target;
        } else {
            env += (target - env) * rel;
        }
        for (int c = 0; c < chCount; c++) {
            double out = (double)(scaled[c] * env) * 2147483647.0;
            if (out >= 2147483647.0) planes[c][i] = INT32_MAX;
            else if (out <= -2147483648.0) planes[c][i] = INT32_MIN;
            else planes[c][i] = (int32_t)lrint(out);
        }
    }
    e->limEnv = env;
}

static void encode_available_frames(Ac3Enc *e, uint8_t **out, size_t *written, size_t *outCap) {
    while (e->fifoSamples >= e->frameSize) {
        av_frame_make_writable(e->frame);
        for (int c = 0; c < e->outChannels; c++) {
            int32_t *src = e->fifo + (size_t)c * (size_t)e->fifoCap;
            memcpy(e->frame->data[c], src, (size_t)e->frameSize * sizeof(int32_t));
            memmove(src, src + e->frameSize,
                    (size_t)(e->fifoSamples - e->frameSize) * sizeof(int32_t));
        }
        e->fifoSamples -= e->frameSize;
        apply_gains_and_limiter(e);
        if (avcodec_send_frame(e->ctx, e->frame) < 0) continue;
        while (avcodec_receive_packet(e->ctx, e->pkt) == 0) {
            append_packet(out, written, outCap, e->pkt->data, (size_t)e->pkt->size);
            av_packet_unref(e->pkt);
        }
    }
}

static int drain_filter_graph_to_fifo(Ac3Enc *e) {
    if (!e->abuffersinkCtx || !e->outFilterFrame) return 0;
    int ret;
    while ((ret = av_buffersink_get_frame(e->abuffersinkCtx, e->outFilterFrame)) >= 0) {
        if (ensure_swr_out(e, e->outFilterFrame) == 0) {
            int outMax = swr_get_out_samples(e->swrOut, e->outFilterFrame->nb_samples);
            if (outMax > 0 && grow_fifo(e, e->fifoSamples + outMax) == 0) {
                uint8_t *dstPtrs[6] = {NULL};
                for (int c = 0; c < e->outChannels; c++) {
                    dstPtrs[c] = (uint8_t *)(e->fifo + (size_t)c * (size_t)e->fifoCap + e->fifoSamples);
                }
                int got = swr_convert(
                    e->swrOut, dstPtrs, outMax,
                    (const uint8_t **)e->outFilterFrame->extended_data,
                    e->outFilterFrame->nb_samples
                );
                if (got > 0) e->fifoSamples += got;
            }
        }
        av_frame_unref(e->outFilterFrame);
    }
    return 0;
}

static int map_pcm_encoding(int encoding, enum AVSampleFormat *fmt, int *bps) {
    switch (encoding) {
        case PCM_ENCODING_8BIT:
            *fmt = AV_SAMPLE_FMT_U8; *bps = 1; return 0;
        case PCM_ENCODING_16BIT:
        case PCM_ENCODING_16BIT_BIG_ENDIAN:
            *fmt = AV_SAMPLE_FMT_S16; *bps = 2; return 0;
        case PCM_ENCODING_24BIT:
        case PCM_ENCODING_24BIT_BIG_ENDIAN:
            *fmt = AV_SAMPLE_FMT_S32; *bps = 3; return 0;
        case PCM_ENCODING_32BIT:
        case PCM_ENCODING_32BIT_BIG_ENDIAN:
            *fmt = AV_SAMPLE_FMT_S32; *bps = 4; return 0;
        case PCM_ENCODING_FLOAT:
            *fmt = AV_SAMPLE_FMT_FLT; *bps = 4; return 0;
        default:
            return -1;
    }
}

static const uint8_t *prepare_input_for_swr(Ac3Enc *e, const uint8_t *in, size_t totalSamples) {
    if (e->inEncoding == PCM_ENCODING_8BIT ||
        e->inEncoding == PCM_ENCODING_16BIT ||
        e->inEncoding == PCM_ENCODING_32BIT ||
        e->inEncoding == PCM_ENCODING_FLOAT) {
        return in;
    }

    size_t outBytes = totalSamples * (size_t)av_get_bytes_per_sample(e->swrInFmt);
    if (outBytes > e->stageCap) {
        uint8_t *nb = (uint8_t *)realloc(e->stageBuf, outBytes);
        if (!nb) return NULL;
        e->stageBuf = nb;
        e->stageCap = outBytes;
    }

    if (e->inEncoding == PCM_ENCODING_16BIT_BIG_ENDIAN) {
        int16_t *dst = (int16_t *)e->stageBuf;
        for (size_t i = 0; i < totalSamples; i++) {
            const uint8_t *p = in + i * 2;
            dst[i] = (int16_t)(((uint16_t)p[0] << 8) | (uint16_t)p[1]);
        }
    } else if (e->inEncoding == PCM_ENCODING_24BIT) {
        int32_t *dst = (int32_t *)e->stageBuf;
        for (size_t i = 0; i < totalSamples; i++) {
            const uint8_t *p = in + i * 3;
            uint32_t v = ((uint32_t)p[0] << 8) | ((uint32_t)p[1] << 16) | ((uint32_t)p[2] << 24);
            dst[i] = (int32_t)v;
        }
    } else if (e->inEncoding == PCM_ENCODING_24BIT_BIG_ENDIAN) {
        int32_t *dst = (int32_t *)e->stageBuf;
        for (size_t i = 0; i < totalSamples; i++) {
            const uint8_t *p = in + i * 3;
            uint32_t v = ((uint32_t)p[2] << 8) | ((uint32_t)p[1] << 16) | ((uint32_t)p[0] << 24);
            dst[i] = (int32_t)v;
        }
    } else if (e->inEncoding == PCM_ENCODING_32BIT_BIG_ENDIAN) {
        int32_t *dst = (int32_t *)e->stageBuf;
        for (size_t i = 0; i < totalSamples; i++) {
            const uint8_t *p = in + i * 4;
            uint32_t v = ((uint32_t)p[0] << 24) | ((uint32_t)p[1] << 16) |
                         ((uint32_t)p[2] << 8) | (uint32_t)p[3];
            dst[i] = (int32_t)v;
        }
    }
    return e->stageBuf;
}

Ac3Enc *ac3enc_core_open(
    int inSampleRate,
    int inChannels,
    int inEncoding,
    int outSampleRate,
    int outChannels,
    int bitRate,
    int upmixMode
) {
    av_log_set_level(AV_LOG_WARNING);
    av_log_set_callback(ac3enc_av_log_cb);

    enum AVSampleFormat swrInFmt;
    int bps = 0;
    if (map_pcm_encoding(inEncoding, &swrInFmt, &bps) < 0) {
        LOGE("unsupported input PCM encoding=%d", inEncoding);
        return NULL;
    }

    const AVCodec *codec = avcodec_find_encoder(AV_CODEC_ID_AC3);
    if (!codec) { LOGE("no AC3 encoder in this ffmpeg build"); return NULL; }

    Ac3Enc *e = (Ac3Enc *)calloc(1, sizeof(Ac3Enc));
    if (!e) return NULL;
    pthread_mutex_init(&e->gainLock, NULL);
    for (int i = 0; i < 4; i++) e->gainGroups[i] = 1.0f;
    e->limEnv = 1.0f;
    e->limReleaseCoef = (outSampleRate > 0)
        ? (1.0f - expf(-1.0f / (AC3_LIMITER_RELEASE_S * (float)outSampleRate)))
        : 0.0f;
    e->codec = codec;
    e->inEncoding = inEncoding;
    e->swrInFmt = swrInFmt;
    e->inBytesPerSample = bps;
    e->inSampleRate = inSampleRate;
    e->inChannels = inChannels;
    e->outSampleRate = outSampleRate;
    e->outChannels = outChannels > 6 ? 6 : (outChannels < 1 ? 1 : outChannels);
    e->bitRate = bitRate;

    /* Upmix applies only to mono/stereo sources targeting 5.1 output */
    e->upmixMode = (inChannels <= 2 && e->outChannels == 6 && upmixMode > AC3_UPMIX_OFF)
        ? upmixMode
        : AC3_UPMIX_OFF;

    if (inChannels <= 8) {
        av_channel_layout_default(&e->inLayout, inChannels);
    }
    if (e->inLayout.nb_channels != inChannels) {
        av_channel_layout_uninit(&e->inLayout);
        e->inLayout.order = AV_CHANNEL_ORDER_UNSPEC;
        e->inLayout.nb_channels = inChannels;
    }
    set_ac3_out_layout(&e->outLayout, e->outChannels);

    if (ac3enc_open_codec(e) < 0 || ac3enc_init_swr(e) < 0 || ac3enc_init_filter_graph(e) < 0) {
        ac3enc_core_close(e);
        return NULL;
    }

    e->frameSize = e->ctx->frame_size > 0 ? e->ctx->frame_size : AC3_FRAME_SAMPLES;
    e->frame = av_frame_alloc();
    e->pkt = av_packet_alloc();
    e->outFilterFrame = av_frame_alloc();
    if (!e->frame || !e->pkt || !e->outFilterFrame) {
        ac3enc_core_close(e);
        return NULL;
    }
    e->frame->format = AV_SAMPLE_FMT_S32P;
    e->frame->nb_samples = e->frameSize;
    e->frame->sample_rate = e->outSampleRate;
    av_channel_layout_copy(&e->frame->ch_layout, &e->ctx->ch_layout);
    if (av_frame_get_buffer(e->frame, 0) < 0) { ac3enc_core_close(e); return NULL; }

    e->fifo = (int32_t *)malloc((size_t)e->frameSize * (size_t)e->outChannels * sizeof(int32_t));
    if (!e->fifo) { ac3enc_core_close(e); return NULL; }
    e->fifoCap = e->frameSize;
    e->fifoSamples = 0;

    LOGI("opened: in=%dHz/%dch/enc=%d -> out=%dHz/%dch br=%d upmix=%d frameSize=%d",
         inSampleRate, inChannels, inEncoding, outSampleRate, e->outChannels,
         bitRate, e->upmixMode, e->frameSize);
    return e;
}

uint8_t *ac3enc_core_encode(
    Ac3Enc *e,
    const uint8_t *pcm,
    size_t pcmLenBytes,
    int samplesPerChannel,
    size_t *outSize
) {
    if (outSize) *outSize = 0;
    if (!e || !pcm || samplesPerChannel <= 0) return NULL;
    size_t expectedBytes = (size_t)samplesPerChannel * (size_t)e->inChannels * (size_t)e->inBytesPerSample;
    if (pcmLenBytes < expectedBytes) return NULL;

    const uint8_t *swrIn = prepare_input_for_swr(e, pcm, (size_t)samplesPerChannel * (size_t)e->inChannels);
    if (!swrIn) return NULL;

    int outMax = swr_get_out_samples(e->swr, samplesPerChannel);
    if (outMax < 0) return NULL;

    if (uses_filter_upmix(e->upmixMode)) {
        if (ensure_in_filter_frame(e, outMax) < 0) return NULL;
        uint8_t *dstPtrs[2] = { e->inFilterFrame->data[0], e->inFilterFrame->data[1] };
        const uint8_t *srcArr[1] = { swrIn };
        int got = swr_convert(e->swr, dstPtrs, outMax, srcArr, samplesPerChannel);
        if (got < 0) {
            LOGE("swr_convert(upmix) failed err=%d", got);
            return NULL;
        }
        if (got > 0) {
            e->inFilterFrame->nb_samples = got;
            e->inFilterFrame->pts = e->filterPts;
            e->filterPts += got;
            int addRet = av_buffersrc_add_frame_flags(e->abufferCtx, e->inFilterFrame, AV_BUFFERSRC_FLAG_KEEP_REF);
            if (addRet < 0) {
                LOGE("av_buffersrc_add_frame failed err=%d", addRet);
                return NULL;
            }
            drain_filter_graph_to_fifo(e);
        }
    } else {
        if (grow_fifo(e, e->fifoSamples + outMax) < 0) return NULL;
        uint8_t *dstPtrs[6] = {NULL};
        for (int c = 0; c < e->outChannels; c++) {
            dstPtrs[c] = (uint8_t *)(e->fifo + (size_t)c * (size_t)e->fifoCap + e->fifoSamples);
        }
        const uint8_t *srcArr[1] = { swrIn };
        int got = swr_convert(e->swr, dstPtrs, outMax, srcArr, samplesPerChannel);
        if (got < 0) {
            LOGE("swr_convert failed err=%d", got);
            return NULL;
        }
        e->fifoSamples += got;
    }

    size_t outCap = (size_t)(e->fifoSamples / e->frameSize + 2) * 4096;
    size_t written = 0;
    uint8_t *out = (uint8_t *)malloc(outCap);
    if (!out) return NULL;

    encode_available_frames(e, &out, &written, &outCap);
    if (written == 0) {
        free(out);
        return NULL;
    }
    if (outSize) *outSize = written;
    return out;
}

void ac3enc_core_flush(Ac3Enc *e) {
    if (!e) return;
    /* ac3_fixed lacks AV_CODEC_CAP_ENCODER_FLUSH; reopen cleanly on seek. */
    e->fifoSamples = 0;
    e->limEnv = 1.0f;
    ac3enc_init_swr(e);
    ac3enc_init_filter_graph(e);
    ac3enc_open_codec(e);
}

uint8_t *ac3enc_core_drain(Ac3Enc *e, size_t *outSize) {
    if (outSize) *outSize = 0;
    if (!e || !e->ctx) return NULL;

    size_t outCap = 16384;
    size_t written = 0;
    uint8_t *out = (uint8_t *)malloc(outCap);
    if (!out) return NULL;

    if (uses_filter_upmix(e->upmixMode)) {
        if (e->swr) {
            int outMax = swr_get_out_samples(e->swr, 0);
            if (outMax > 0 && ensure_in_filter_frame(e, outMax) == 0) {
                uint8_t *dstPtrs[2] = { e->inFilterFrame->data[0], e->inFilterFrame->data[1] };
                int got = swr_convert(e->swr, dstPtrs, outMax, NULL, 0);
                if (got > 0) {
                    e->inFilterFrame->nb_samples = got;
                    e->inFilterFrame->pts = e->filterPts;
                    e->filterPts += got;
                    av_buffersrc_add_frame_flags(e->abufferCtx, e->inFilterFrame, AV_BUFFERSRC_FLAG_KEEP_REF);
                }
            }
        }
        if (e->abufferCtx) {
            av_buffersrc_add_frame_flags(e->abufferCtx, NULL, 0);
            drain_filter_graph_to_fifo(e);
        }
        if (e->swrOut) {
            int outMax = swr_get_out_samples(e->swrOut, 0);
            if (outMax > 0 && grow_fifo(e, e->fifoSamples + outMax) == 0) {
                uint8_t *dstPtrs[6] = {NULL};
                for (int c = 0; c < e->outChannels; c++) {
                    dstPtrs[c] = (uint8_t *)(e->fifo + (size_t)c * (size_t)e->fifoCap + e->fifoSamples);
                }
                int got = swr_convert(e->swrOut, dstPtrs, outMax, NULL, 0);
                if (got > 0) e->fifoSamples += got;
            }
        }
    } else if (e->swr) {
        int outMax = swr_get_out_samples(e->swr, 0);
        if (outMax > 0 && grow_fifo(e, e->fifoSamples + outMax) == 0) {
            uint8_t *dstPtrs[6] = {NULL};
            for (int c = 0; c < e->outChannels; c++) {
                dstPtrs[c] = (uint8_t *)(e->fifo + (size_t)c * (size_t)e->fifoCap + e->fifoSamples);
            }
            int got = swr_convert(e->swr, dstPtrs, outMax, NULL, 0);
            if (got > 0) e->fifoSamples += got;
        }
    }

    encode_available_frames(e, &out, &written, &outCap);

    if (e->fifoSamples > 0 && grow_fifo(e, e->frameSize) == 0) {
        int pad = e->frameSize - e->fifoSamples;
        for (int c = 0; c < e->outChannels; c++) {
            memset(e->fifo + (size_t)c * (size_t)e->fifoCap + e->fifoSamples, 0,
                   (size_t)pad * sizeof(int32_t));
        }
        e->fifoSamples = e->frameSize;
        encode_available_frames(e, &out, &written, &outCap);
    }

    if (avcodec_send_frame(e->ctx, NULL) == 0) {
        while (avcodec_receive_packet(e->ctx, e->pkt) == 0) {
            append_packet(&out, &written, &outCap, e->pkt->data, (size_t)e->pkt->size);
            av_packet_unref(e->pkt);
        }
    }

    e->fifoSamples = 0;
    e->limEnv = 1.0f;
    ac3enc_init_swr(e);
    ac3enc_init_filter_graph(e);
    ac3enc_open_codec(e);

    if (written == 0) {
        free(out);
        return NULL;
    }
    if (outSize) *outSize = written;
    return out;
}

void ac3enc_core_set_gains(
    Ac3Enc *e,
    float frontGain,
    float centerGain,
    float surroundGain,
    float lfeGain
) {
    if (!e) return;
    pthread_mutex_lock(&e->gainLock);
    e->gainGroups[0] = frontGain < 0.0f ? 0.0f : frontGain;
    e->gainGroups[1] = centerGain < 0.0f ? 0.0f : centerGain;
    e->gainGroups[2] = surroundGain < 0.0f ? 0.0f : surroundGain;
    e->gainGroups[3] = lfeGain < 0.0f ? 0.0f : lfeGain;
    pthread_mutex_unlock(&e->gainLock);
}

void ac3enc_core_close(Ac3Enc *e) {
    if (!e) return;
    free_filter_graph(e);
    if (e->inFilterFrame) av_frame_free(&e->inFilterFrame);
    if (e->outFilterFrame) av_frame_free(&e->outFilterFrame);
    if (e->swr) swr_free(&e->swr);
    if (e->ctx) avcodec_free_context(&e->ctx);
    if (e->frame) av_frame_free(&e->frame);
    if (e->pkt) av_packet_free(&e->pkt);
    av_channel_layout_uninit(&e->inLayout);
    av_channel_layout_uninit(&e->outLayout);
    pthread_mutex_destroy(&e->gainLock);
    free(e->fifo);
    free(e->stageBuf);
    free(e);
}
