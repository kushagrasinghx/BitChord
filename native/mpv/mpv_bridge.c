// JNI glue between MpvEngine and the vendored libmpv (see ../README.md).
//
// Deliberately thread-free: every entry point runs on the calling thread and
// returns at once. libmpv objects are thread-safe, so Kotlin drives playback
// (loadfile, seek, properties) and drains the event queue
// (nativePollEvents, non-blocking) off its existing loops instead of this
// file owning a wakeup thread with a global JVM reference in it.

#include <jni.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#include <mpv/client.h>

#define POLL_DRAIN_MAX 64

// nativePollEvents bits. STOP/QUIT/REDIRECT end a file the app itself ended
// or replaced, so only EOF (play it on) and ERROR (surface it) are reported.
#define POLL_EOF 1
#define POLL_ERROR 2

static jlong ptr(mpv_handle *h) { return (jlong)(intptr_t)h; }
static mpv_handle *handle(jlong h) { return (mpv_handle *)(intptr_t)h; }

JNIEXPORT jlong JNICALL
Java_com_music_bitchord_playback_mpv_MpvEngine_nativeCreate(JNIEnv *env, jclass clazz) {
    (void)env;
    (void)clazz;
    mpv_handle *h = mpv_create();
    if (!h) return 0;
    // Never read user or system configs: the app, not the device, decides.
    mpv_set_option_string(h, "config", "no");
    mpv_set_option_string(h, "terminal", "no");
    mpv_set_option_string(h, "msg-level", "all=warn");
    // Stay up with nothing loaded: EOF parks in idle rather than killing the
    // instance the queue is standing on.
    mpv_set_option_string(h, "idle", "yes");
    // Audio only. The audiotrack driver is what the vendored build targets.
    mpv_set_option_string(h, "vid", "no");
    mpv_set_option_string(h, "ao", "audiotrack");
    mpv_set_option_string(h, "audio-client-name", "BitChord");
    mpv_set_option_string(h, "gapless-audio", "yes");
    mpv_set_option_string(h, "volume-max", "100");
    mpv_set_option_string(h, "ytdl", "no");
    // The app hands over direct stream URLs; reconnects ride out blips.
    mpv_set_option_string(h, "stream-lavf-o",
                           "reconnect=1,reconnect_streamed=1,reconnect_on_network_error=1");
    if (mpv_initialize(h) < 0) {
        mpv_terminate_destroy(h);
        return 0;
    }
    return ptr(h);
}

JNIEXPORT void JNICALL
Java_com_music_bitchord_playback_mpv_MpvEngine_nativeDestroy(JNIEnv *env, jclass clazz, jlong h) {
    (void)env;
    (void)clazz;
    if (h) mpv_terminate_destroy(handle(h));
}

JNIEXPORT jint JNICALL
Java_com_music_bitchord_playback_mpv_MpvEngine_nativeLoadFile(
    JNIEnv *env, jclass clazz, jlong h, jstring url, jstring options) {
    (void)clazz;
    if (!h) return MPV_ERROR_INVALID_PARAMETER;
    const char *urlPtr = (*env)->GetStringUTFChars(env, url, NULL);
    const char *optsPtr = (options != NULL) ? (*env)->GetStringUTFChars(env, options, NULL) : NULL;
    // File-local options ride the fourth loadfile argument, never the global
    // namespace — per-track headers must not leak into the next track.
    const char *args[5];
    args[0] = "loadfile";
    args[1] = urlPtr;
    args[2] = "replace";
    int n = 3;
    if (optsPtr && optsPtr[0]) args[n++] = optsPtr;
    args[n] = NULL;
    int rc = mpv_command(handle(h), args);
    (*env)->ReleaseStringUTFChars(env, url, urlPtr);
    if (optsPtr) (*env)->ReleaseStringUTFChars(env, options, optsPtr);
    return rc;
}

JNIEXPORT void JNICALL
Java_com_music_bitchord_playback_mpv_MpvEngine_nativeStop(JNIEnv *env, jclass clazz, jlong h) {
    (void)env;
    (void)clazz;
    if (!h) return;
    const char *args[] = {"stop", NULL};
    mpv_command(handle(h), (const char **)args);
}

JNIEXPORT void JNICALL
Java_com_music_bitchord_playback_mpv_MpvEngine_nativeSetPaused(
    JNIEnv *env, jclass clazz, jlong h, jboolean paused) {
    (void)env;
    (void)clazz;
    if (!h) return;
    int flag = paused ? 1 : 0;
    mpv_set_property(handle(h), "pause", MPV_FORMAT_FLAG, &flag);
}

JNIEXPORT void JNICALL
Java_com_music_bitchord_playback_mpv_MpvEngine_nativeSeek(
    JNIEnv *env, jclass clazz, jlong h, jdouble seconds) {
    (void)env;
    (void)clazz;
    if (!h) return;
    char buf[32];
    snprintf(buf, sizeof(buf), "%.3f", seconds);
    const char *args[] = {"seek", buf, "absolute", NULL};
    mpv_command(handle(h), (const char **)args);
}

JNIEXPORT void JNICALL
Java_com_music_bitchord_playback_mpv_MpvEngine_nativeSetVolume(
    JNIEnv *env, jclass clazz, jlong h, jfloat volume01) {
    (void)env;
    (void)clazz;
    if (!h) return;
    double v = volume01 * 100.0;
    if (v < 0) v = 0;
    if (v > 100) v = 100;
    mpv_set_property(handle(h), "volume", MPV_FORMAT_DOUBLE, &v);
}

JNIEXPORT void JNICALL
Java_com_music_bitchord_playback_mpv_MpvEngine_nativeSetDouble(
    JNIEnv *env, jclass clazz, jlong h, jstring name, jdouble value) {
    (void)env;
    (void)clazz;
    if (!h) return;
    const char *namePtr = (*env)->GetStringUTFChars(env, name, NULL);
    mpv_set_property(handle(h), namePtr, MPV_FORMAT_DOUBLE, &value);
    (*env)->ReleaseStringUTFChars(env, name, namePtr);
}

JNIEXPORT jdouble JNICALL
Java_com_music_bitchord_playback_mpv_MpvEngine_nativeGetDouble(
    JNIEnv *env, jclass clazz, jlong h, jstring name) {
    (void)clazz;
    if (!h) return -1.0;
    const char *namePtr = (*env)->GetStringUTFChars(env, name, NULL);
    double out = 0;
    int rc = mpv_get_property(handle(h), namePtr, MPV_FORMAT_DOUBLE, &out);
    (*env)->ReleaseStringUTFChars(env, name, namePtr);
    if (rc < 0) return -1.0;
    return out;
}

JNIEXPORT jboolean JNICALL
Java_com_music_bitchord_playback_mpv_MpvEngine_nativeGetFlag(
    JNIEnv *env, jclass clazz, jlong h, jstring name) {
    (void)clazz;
    if (!h) return 0;
    const char *namePtr = (*env)->GetStringUTFChars(env, name, NULL);
    int out = 0;
    int rc = mpv_get_property(handle(h), namePtr, MPV_FORMAT_FLAG, &out);
    (*env)->ReleaseStringUTFChars(env, name, namePtr);
    return (rc >= 0 && out) ? 1 : 0;
}

JNIEXPORT jint JNICALL
Java_com_music_bitchord_playback_mpv_MpvEngine_nativePollEvents(JNIEnv *env, jclass clazz, jlong h) {
    (void)env;
    (void)clazz;
    if (!h) return 0;
    mpv_handle *ctx = handle(h);
    int mask = 0;
    for (int i = 0; i < POLL_DRAIN_MAX; i++) {
        mpv_event *event = mpv_wait_event(ctx, 0.0);
        if (!event || event->event_id == MPV_EVENT_NONE) break;
        if (event->event_id == MPV_EVENT_END_FILE) {
            mpv_event_end_file *end = (mpv_event_end_file *)event->data;
            if (end && end->reason == MPV_END_FILE_REASON_EOF) {
                mask |= POLL_EOF;
            } else if (end && end->reason == MPV_END_FILE_REASON_ERROR) {
                mask |= POLL_ERROR;
            }
        } else if (event->event_id == MPV_EVENT_SHUTDOWN) {
            break;
        }
    }
    return mask;
}
