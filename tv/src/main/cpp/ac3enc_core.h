/*
 * ac3enc_core.h - Pure C AC-3 encoder, live volume/limiter DSP, and
 * stereo-to-5.1 software upmix core shared by ac3enc_jni.c and ac3_upmix_bench.c.
 */
#ifndef AC3ENC_CORE_H
#define AC3ENC_CORE_H

#include <stddef.h>
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

/* Media3 C.ENCODING_PCM_* constants */
#define PCM_ENCODING_16BIT            2
#define PCM_ENCODING_8BIT             3
#define PCM_ENCODING_FLOAT            4
#define PCM_ENCODING_24BIT            21
#define PCM_ENCODING_32BIT            22
#define PCM_ENCODING_16BIT_BIG_ENDIAN 0x10000000
#define PCM_ENCODING_24BIT_BIG_ENDIAN 0x30000000
#define PCM_ENCODING_32BIT_BIG_ENDIAN 0x40000000

/* Stereo -> 5.1 software upmix modes (matching StereoUpmixMode.nativeId) */
#define AC3_UPMIX_OFF              0
#define AC3_UPMIX_MUSIC_MATRIX     1
#define AC3_UPMIX_PRO_LOGIC_MOVIE  2
#define AC3_UPMIX_PRO_LOGIC_MUSIC  3

typedef struct Ac3Enc Ac3Enc;

Ac3Enc *ac3enc_core_open(
    int inSampleRate,
    int inChannels,
    int inEncoding,
    int outSampleRate,
    int outChannels,
    int bitRate,
    int upmixMode
);

/*
 * Encodes samplesPerChannel of interleaved linear PCM.
 * On success with 1+ encoded AC-3 frames, sets *outSize and returns a heap
 * buffer owned by the caller (free with free()); returns NULL when buffering or error.
 */
uint8_t *ac3enc_core_encode(
    Ac3Enc *e,
    const uint8_t *pcm,
    size_t pcmLenBytes,
    int samplesPerChannel,
    size_t *outSize
);

void ac3enc_core_flush(Ac3Enc *e);

uint8_t *ac3enc_core_drain(Ac3Enc *e, size_t *outSize);

void ac3enc_core_set_gains(
    Ac3Enc *e,
    float frontGain,
    float centerGain,
    float surroundGain,
    float lfeGain
);

void ac3enc_core_close(Ac3Enc *e);

#ifdef __cplusplus
}
#endif

#endif /* AC3ENC_CORE_H */
