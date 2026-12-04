// Discord Rich Presence without login, through Discord's Social SDK.
//
// Built only when app/libs/discord_partner_sdk.aar is present (see
// CMakeLists.txt). Uses the SDK's unauthenticated RPC transport: no Connect(),
// no OAuth, just an application id and UpdateRichPresence, which the SDK
// hands to the Discord app signed in on this phone (Social SDK 1.10+).
//
// What to show and when to clear it is decided in Kotlin (SocialPresence.kt);
// this file only copies already-validated fields into a discordpp::Activity.
// Every call arrives on the one thread DiscordSocialSdk.kt confines the SDK to,
// RunCallbacks() included, so nothing here locks.

#define DISCORDPP_IMPLEMENTATION
#include "discordpp.h"

#include <android/log.h>
#include <jni.h>

#include <cstdint>
#include <memory>
#include <optional>
#include <string>

#define BRIDGE(name) Java_com_music_bitchord_data_discord_socialsdk_DiscordSocialSdk_##name

namespace {

constexpr const char* kTag = "BitChordDiscordSdk";

std::unique_ptr<discordpp::Client> gClient;

std::optional<std::string> optString(JNIEnv* env, jstring value) {
    if (value == nullptr) return std::nullopt;
    const char* chars = env->GetStringUTFChars(value, nullptr);
    if (chars == nullptr) return std::nullopt;
    std::string out(chars);
    env->ReleaseStringUTFChars(value, chars);
    return out;
}

std::optional<std::string_view> view(const std::optional<std::string>& value) {
    if (!value) return std::nullopt;
    return std::string_view(*value);
}

// Kotlin's SocialActivityType ordinals, mapped by name rather than cast, so the
// SDK's own enum numbering can never leak through.
discordpp::ActivityTypes activityType(jint ordinal) {
    switch (ordinal) {
        case 0: return discordpp::ActivityTypes::Playing;
        case 2: return discordpp::ActivityTypes::Watching;
        case 3: return discordpp::ActivityTypes::Competing;
        default: return discordpp::ActivityTypes::Listening;
    }
}

// Kotlin's SocialStatusDisplay ordinals.
discordpp::StatusDisplayTypes statusDisplay(jint ordinal) {
    return ordinal == 1 ? discordpp::StatusDisplayTypes::Details : discordpp::StatusDisplayTypes::State;
}

}  // namespace

extern "C" {

JNIEXPORT jboolean JNICALL BRIDGE(nativeLinked)(JNIEnv*, jobject) { return JNI_TRUE; }

JNIEXPORT void JNICALL BRIDGE(nativeStart)(JNIEnv*, jobject, jlong applicationId) {
    gClient = std::make_unique<discordpp::Client>();
    gClient->SetApplicationId(static_cast<uint64_t>(applicationId));
}

JNIEXPORT void JNICALL BRIDGE(nativeUpdate)(
    JNIEnv* env, jobject,
    jint type, jstring name,
    jstring details, jstring detailsUrl, jstring state,
    jstring largeImage, jstring largeText,
    jlong startMs, jlong endMs, jint display,
    jobjectArray buttonLabels, jobjectArray buttonUrls) {
    if (!gClient) return;

    const auto nameValue = optString(env, name);
    const auto detailsValue = optString(env, details);
    const auto detailsUrlValue = optString(env, detailsUrl);
    const auto stateValue = optString(env, state);
    const auto largeImageValue = optString(env, largeImage);
    const auto largeTextValue = optString(env, largeText);

    discordpp::Activity activity;
    activity.SetType(activityType(type));
    if (nameValue) activity.SetName(*nameValue);
    activity.SetDetails(view(detailsValue));
    activity.SetDetailsUrl(view(detailsUrlValue));
    activity.SetState(view(stateValue));
    activity.SetStatusDisplayType(statusDisplay(display));

    if (largeImageValue || largeTextValue) {
        discordpp::ActivityAssets assets;
        assets.SetLargeImage(view(largeImageValue));
        assets.SetLargeText(view(largeTextValue));
        activity.SetAssets(assets);
    }

    // Milliseconds since the epoch, which is what ActivityTimestamps stores.
    // An end below zero means the track's length is unknown: count up instead.
    discordpp::ActivityTimestamps timestamps;
    timestamps.SetStart(static_cast<uint64_t>(startMs));
    if (endMs >= 0) timestamps.SetEnd(static_cast<uint64_t>(endMs));
    activity.SetTimestamps(timestamps);

    const jsize buttons = buttonLabels == nullptr ? 0 : env->GetArrayLength(buttonLabels);
    for (jsize i = 0; i < buttons && i < 2; ++i) {
        auto label = optString(env, static_cast<jstring>(env->GetObjectArrayElement(buttonLabels, i)));
        auto url = optString(env, static_cast<jstring>(env->GetObjectArrayElement(buttonUrls, i)));
        if (!label || !url) continue;
        discordpp::ActivityButton button;
        button.SetLabel(*label);
        button.SetUrl(*url);
        activity.AddButton(button);
    }

    gClient->UpdateRichPresence(activity, [](discordpp::ClientResult result) {
        if (!result.Successful()) {
            __android_log_print(ANDROID_LOG_WARN, kTag, "UpdateRichPresence failed: %s",
                                result.ToString().c_str());
        }
    });
}

JNIEXPORT void JNICALL BRIDGE(nativeClear)(JNIEnv*, jobject) {
    if (gClient) gClient->ClearRichPresence();
}

JNIEXPORT void JNICALL BRIDGE(nativeRunCallbacks)(JNIEnv*, jobject) {
    discordpp::RunCallbacks();
}

JNIEXPORT void JNICALL BRIDGE(nativeStop)(JNIEnv*, jobject) {
    if (gClient) gClient->ClearRichPresence();
    gClient.reset();
}

}  // extern "C"
