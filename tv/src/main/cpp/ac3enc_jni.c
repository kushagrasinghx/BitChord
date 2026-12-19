/*
 * ac3enc_jni.c - Thin JNI wrapper around ac3enc_core.c for
 * com.music.bitchord.ui.tv.audio.Ac3Encoder.
 */
#include <jni.h>
#include <stdint.h>
#include <stdlib.h>

#include "ac3enc_core.h"

JNIEXPORT jlong JNICALL
Java_com_music_bitchord_ui_tv_audio_Ac3Encoder_nativeOpenWithUpmix(
    JNIEnv *env, jclass clazz,
    jint inSampleRate, jint inChannels,
    jint inEncoding, jint outSampleRate,
    jint outChannels, jint bitRate,
    jint upmixMode
) {
    (void)env; (void)clazz;
    Ac3Enc *e = ac3enc_core_open(
        inSampleRate, inChannels, inEncoding,
        outSampleRate, outChannels, bitRate, upmixMode
    );
    return (jlong)(intptr_t)e;
}

JNIEXPORT jlong JNICALL
Java_com_music_bitchord_ui_tv_audio_Ac3Encoder_nativeOpen(
    JNIEnv *env, jclass clazz,
    jint inSampleRate, jint inChannels,
    jint inEncoding, jint outSampleRate,
    jint outChannels, jint bitRate
) {
    return Java_com_music_bitchord_ui_tv_audio_Ac3Encoder_nativeOpenWithUpmix(
        env, clazz, inSampleRate, inChannels, inEncoding,
        outSampleRate, outChannels, bitRate, AC3_UPMIX_OFF
    );
}

JNIEXPORT jbyteArray JNICALL
Java_com_music_bitchord_ui_tv_audio_Ac3Encoder_nativeEncode(
    JNIEnv *env, jclass clazz,
    jlong handle, jbyteArray pcm, jint samplesPerChannel
) {
    (void)clazz;
    Ac3Enc *e = (Ac3Enc *)(intptr_t)handle;
    if (!e || !pcm || samplesPerChannel <= 0) return NULL;
    jsize pcmLen = (*env)->GetArrayLength(env, pcm);
    jbyte *in = (*env)->GetByteArrayElements(env, pcm, NULL);
    if (!in) return NULL;

    size_t written = 0;
    uint8_t *out = ac3enc_core_encode(e, (const uint8_t *)in, (size_t)pcmLen, samplesPerChannel, &written);
    (*env)->ReleaseByteArrayElements(env, pcm, in, JNI_ABORT);

    if (!out || written == 0) {
        free(out);
        return NULL;
    }
    jbyteArray result = (*env)->NewByteArray(env, (jsize)written);
    if (result) (*env)->SetByteArrayRegion(env, result, 0, (jsize)written, (const jbyte *)out);
    free(out);
    return result;
}

JNIEXPORT void JNICALL
Java_com_music_bitchord_ui_tv_audio_Ac3Encoder_nativeFlush(
    JNIEnv *env, jclass clazz, jlong handle
) {
    (void)env; (void)clazz;
    ac3enc_core_flush((Ac3Enc *)(intptr_t)handle);
}

JNIEXPORT jbyteArray JNICALL
Java_com_music_bitchord_ui_tv_audio_Ac3Encoder_nativeDrain(
    JNIEnv *env, jclass clazz, jlong handle
) {
    (void)clazz;
    Ac3Enc *e = (Ac3Enc *)(intptr_t)handle;
    if (!e) return NULL;
    size_t written = 0;
    uint8_t *out = ac3enc_core_drain(e, &written);
    if (!out || written == 0) {
        free(out);
        return NULL;
    }
    jbyteArray result = (*env)->NewByteArray(env, (jsize)written);
    if (result) (*env)->SetByteArrayRegion(env, result, 0, (jsize)written, (const jbyte *)out);
    free(out);
    return result;
}

JNIEXPORT void JNICALL
Java_com_music_bitchord_ui_tv_audio_Ac3Encoder_nativeSetGains(
    JNIEnv *env, jclass clazz,
    jlong handle, jfloat frontGain,
    jfloat centerGain, jfloat surroundGain,
    jfloat lfeGain
) {
    (void)env; (void)clazz;
    ac3enc_core_set_gains((Ac3Enc *)(intptr_t)handle, frontGain, centerGain, surroundGain, lfeGain);
}

JNIEXPORT void JNICALL
Java_com_music_bitchord_ui_tv_audio_Ac3Encoder_nativeClose(
    JNIEnv *env, jclass clazz, jlong handle
) {
    (void)env; (void)clazz;
    ac3enc_core_close((Ac3Enc *)(intptr_t)handle);
}
