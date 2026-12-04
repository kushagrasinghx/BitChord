package com.music.bitchord.data.discord.socialsdk

import android.app.Activity
import android.util.Log
import com.music.bitchord.BuildConfig
import com.music.bitchord.data.discord.DiscordApplication
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.Executors

/**
 * Discord Rich Presence without a login, through Discord's Social SDK.
 *
 * The SDK talks to the Discord app installed on this phone, so nothing here
 * holds an account token: the presence goes out as whoever is signed in to
 * Discord, and only while they are. It is the opposite trade to
 * [DiscordRPC][com.music.bitchord.data.discord.DiscordRPC], which needs the
 * token but no Discord app.
 *
 * The SDK is proprietary and only linked when a builder drops it into
 * app/libs (see app/build.gradle.kts); [linked] is false otherwise and every
 * call here is a no-op. What to show is decided in [planSocialPresence]; this
 * object only carries the result across JNI.
 *
 * The SDK is not thread-safe, so every native call, [nativeRunCallbacks]
 * included, runs on [sdkThread].
 */
object DiscordSocialSdk {
    private const val TAG = "BitChordDiscordSdk"

    /** How often the SDK's callbacks are pumped while there is something to pump. */
    private const val PUMP_INTERVAL_MS = 250L

    /** How long pumping continues after a clear, for its result to arrive. */
    private const val PUMP_TAIL_MS = 5_000L

    // Lazy, and behind the BuildConfig check in [linked]: a build without the
    // SDK never loads even the stub.
    private val libraryLoaded: Boolean by lazy {
        runCatching {
            System.loadLibrary("bitchord_discord")
            true
        }.getOrElse {
            Log.w(TAG, "Discord bridge library failed to load", it)
            false
        }
    }

    /** Whether this build carries the Social SDK. False for every build without the AAR. */
    val linked: Boolean by lazy {
        BuildConfig.DISCORD_SOCIAL_SDK && libraryLoaded && runCatching { nativeLinked() }.getOrDefault(false)
    }

    private val _activityRegistered = MutableStateFlow(false)

    /**
     * True once an activity of this process has been handed to the SDK. The
     * SDK reaches the Discord app through it, so a presence is only attempted
     * after the app has been opened at least once in this process — a service
     * started by a media button alone waits until then.
     */
    val activityRegistered: StateFlow<Boolean> = _activityRegistered.asStateFlow()

    private val sdkThread = Executors.newSingleThreadExecutor { r ->
        Thread(r, "discord-social-sdk").apply { isDaemon = true }
    }.asCoroutineDispatcher()

    private val scope = CoroutineScope(SupervisorJob() + sdkThread)

    // Confined to sdkThread.
    private var started = false
    private var current: SocialActivity? = null
    private var pumpUntil = 0L
    private var pumpJob: Job? = null

    /**
     * Hands [activity] to the SDK, as `DiscordSocialSdkInit.setEngineActivity`
     * must be before any call. Called from every MainActivity.onCreate, so a
     * recreated activity replaces the destroyed one.
     *
     * Reached by reflection because the class only exists in builds that link
     * the AAR; in the rest this returns before touching it.
     */
    fun registerActivity(activity: Activity) {
        if (!linked) return
        runCatching {
            Class.forName("com.discord.socialsdk.DiscordSocialSdkInit")
                .getMethod("setEngineActivity", Activity::class.java)
                .invoke(null, activity)
            _activityRegistered.value = true
        }.onFailure { Log.w(TAG, "setEngineActivity failed", it) }
    }

    /** The Discord application the presence is published under. */
    private fun applicationId(): Long =
        BuildConfig.DISCORD_SOCIAL_SDK_APP_ID.toLongOrNull() ?: DiscordApplication.ID.toLong()

    /** Shows [activity], unless it is what Discord already shows. */
    fun publish(activity: SocialActivity) {
        if (!linked) return
        scope.launch {
            if (!started) {
                nativeStart(applicationId())
                started = true
            }
            if (samePresence(current, activity)) return@launch
            nativeUpdate(
                type = activity.type.ordinal,
                name = activity.name,
                details = activity.details,
                detailsUrl = activity.detailsUrl,
                state = activity.state,
                largeImage = activity.largeImageUrl,
                largeText = activity.largeText,
                startMs = activity.startMs,
                endMs = activity.endMs ?: -1L,
                statusDisplay = activity.statusDisplay.ordinal,
                buttonLabels = activity.buttons.map { it.first }.toTypedArray(),
                buttonUrls = activity.buttons.map { it.second }.toTypedArray(),
            )
            current = activity
            pump()
        }
    }

    /** Takes the presence down; the SDK client stays up so the next track is quick. */
    fun clear() {
        if (!linked) return
        scope.launch {
            if (!started || current == null) return@launch
            nativeClear()
            current = null
            pump()
        }
    }

    /** Clears the presence and lets go of the SDK client, when the route moves away from it. */
    fun stop() {
        if (!linked) return
        scope.launch {
            if (!started) return@launch
            nativeStop()
            started = false
            current = null
            pumpJob?.cancel()
            pumpJob = null
        }
    }

    /**
     * Runs the SDK's callbacks while a presence is up, and for [PUMP_TAIL_MS]
     * after the last call, rather than on a timer for the life of the process:
     * with playback paused there is nothing for it to deliver.
     */
    private fun pump() {
        pumpUntil = System.currentTimeMillis() + PUMP_TAIL_MS
        if (pumpJob?.isActive == true) return
        pumpJob = scope.launch {
            while (isActive && started && (current != null || System.currentTimeMillis() < pumpUntil)) {
                nativeRunCallbacks()
                delay(PUMP_INTERVAL_MS)
            }
        }
    }

    private external fun nativeLinked(): Boolean
    private external fun nativeStart(applicationId: Long)
    private external fun nativeUpdate(
        type: Int,
        name: String,
        details: String?,
        detailsUrl: String?,
        state: String?,
        largeImage: String?,
        largeText: String?,
        startMs: Long,
        endMs: Long,
        statusDisplay: Int,
        buttonLabels: Array<String>,
        buttonUrls: Array<String>,
    )
    private external fun nativeClear()
    private external fun nativeRunCallbacks()
    private external fun nativeStop()
}
