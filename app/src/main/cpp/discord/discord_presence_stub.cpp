// Built when the Discord Social SDK is not in app/libs. Every entry point the
// Kotlin side declares exists, so the library loads, and nativeLinked() tells
// it there is nothing behind them. See DiscordSocialSdk.kt.

#include <jni.h>

#define BRIDGE(name) Java_com_music_bitchord_data_discord_socialsdk_DiscordSocialSdk_##name

extern "C" {

JNIEXPORT jboolean JNICALL BRIDGE(nativeLinked)(JNIEnv*, jobject) { return JNI_FALSE; }

JNIEXPORT void JNICALL BRIDGE(nativeStart)(JNIEnv*, jobject, jlong) {}

JNIEXPORT void JNICALL BRIDGE(nativeUpdate)(
    JNIEnv*, jobject, jint, jstring, jstring, jstring, jstring, jstring, jstring,
    jlong, jlong, jint, jobjectArray, jobjectArray) {}

JNIEXPORT void JNICALL BRIDGE(nativeClear)(JNIEnv*, jobject) {}

JNIEXPORT void JNICALL BRIDGE(nativeRunCallbacks)(JNIEnv*, jobject) {}

JNIEXPORT void JNICALL BRIDGE(nativeStop)(JNIEnv*, jobject) {}

}  // extern "C"
