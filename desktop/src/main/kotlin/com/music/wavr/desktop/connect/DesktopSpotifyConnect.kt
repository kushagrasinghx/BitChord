/*
 * The application-scoped entry point for Spotify Connect on the desktop,
 * ported from Spotishit's ConnectManager (github.com/obeliskbots/spotishit,
 * AGPL-3.0) with the author's permission and slimmed to wavr's needs.
 */
package com.music.wavr.desktop.connect

import com.music.wavr.desktop.connect.auth.ClientTokenClient
import com.music.wavr.desktop.connect.auth.DesktopSpotifyTokenProvider
import com.music.wavr.desktop.player.MpvPlayerEngine
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService

/**
 * Starts the Connect device once, for the life of the process.
 *
 * Everything below the coordinator already exists on this branch: the state
 * machine, the dealer socket, the protobuf writer, the client-token client and
 * the bearer mint. This is the wiring that was missing - storage, token
 * provider, client token, host, coordinator - and the sampling loop that tells
 * the cluster what is playing.
 */
object DesktopSpotifyConnect {

    private const val SAMPLE_INTERVAL_MS = 1_000L

    private val executor: ScheduledExecutorService =
        Executors.newSingleThreadScheduledExecutor { runnable ->
            Thread(runnable, "ConnectDesktop").apply { isDaemon = true }
        }

    @Volatile
    private var coordinator: ConnectSessionCoordinator? = null

    @Volatile
    private var host: DesktopConnectHost? = null

    /** Identifies this build in the app's own log. */
    const val BUILD_MARKER = "connect-desktop-1"

    /**
     * Starts the device. Safe to call more than once; the second call does
     * nothing. [resolveSpotifyTrack] is how a Spotify track id the cluster asks
     * for becomes something this player can actually play - absent, a request
     * for an unknown track is refused honestly instead of playing the wrong
     * song.
     */
    fun init(
        engine: MpvPlayerEngine,
        softwareVersion: String = "1.0",
        resolveSpotifyTrack: (String) -> String? = { null },
    ) {
        synchronized(this) {
            if (coordinator != null) return
            val storage = PreferencesConnectStorage()
            val tokenProvider = DesktopSpotifyTokenProvider()
            val clientToken = ClientTokenClient(
                store = storage,
                softwareVersion = "$softwareVersion.wavr",
            )
            val bridge = DesktopConnectHost(engine, resolveSpotifyTrack)
            host = bridge
            val coord = ConnectSessionCoordinator(
                storage = storage,
                tokenProvider = tokenProvider,
                clientTokenClient = clientToken,
                softwareVersion = softwareVersion,
                displayName = ConnectDeviceName.of(),
                isModeEnabled = { storage.isConnectEnabled() },
            )
            coordinator = coord
            coord.initialize(control = bridge)
            startSampling()
            println(
                "wavr: Connect device '$BUILD_MARKER' as '${ConnectDeviceName.of()}' " +
                    "enabled=${storage.isConnectEnabled()}",
            )
        }
    }

    fun isRunning(): Boolean = coordinator != null

    private fun startSampling() {
        executor.scheduleWithFixedDelay({
            val coord = coordinator ?: return@scheduleWithFixedDelay
            val bridge = host ?: return@scheduleWithFixedDelay
            runCatching { coord.onPlaybackSnapshot(bridge.currentSnapshot()) }
                .onFailure { System.err.println("wavr: connect snapshot failed: ${it.message}") }
        }, SAMPLE_INTERVAL_MS, SAMPLE_INTERVAL_MS, java.util.concurrent.TimeUnit.MILLISECONDS)
    }
}
