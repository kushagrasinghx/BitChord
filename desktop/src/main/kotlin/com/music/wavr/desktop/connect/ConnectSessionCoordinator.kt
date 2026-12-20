/*
 * Spotishit - an open music player framework.
 * Copyright (C) 2026 Spotishit contributors. Portions are derived from the
 * upstream projects listed in NOTICE.md, whose authors retain their copyright.
 *
 * This file is part of Spotishit and is distributed under the terms of the
 * GNU Affero General Public License version 3. See LICENSE and NOTICE.md in
 * the project root. Spotishit is not affiliated with, endorsed by, or
 * sponsored by any music streaming service.
 */
package com.music.wavr.desktop.connect

import com.music.wavr.desktop.connect.auth.ClientTokenClient
import com.music.wavr.desktop.connect.auth.SpotifyToken
import com.music.wavr.desktop.connect.auth.SpotifyTokenProvider
import com.music.wavr.desktop.connect.core.ClusterParser
import com.music.wavr.desktop.connect.core.ClusterSnapshot
import com.music.wavr.desktop.connect.core.ConnectStateMachine
import com.music.wavr.desktop.connect.core.ConnectionEffect
import com.music.wavr.desktop.connect.core.DealerConnectionState
import com.music.wavr.desktop.connect.core.DealerFrame
import com.music.wavr.desktop.connect.core.FocusLossGuard
import com.music.wavr.desktop.connect.core.RemoteCommandParser
import com.music.wavr.desktop.connect.core.TakeoverGuard
import com.music.wavr.desktop.connect.net.ConnectHttpClient
import com.music.wavr.desktop.connect.net.DealerTransport
import com.music.wavr.desktop.connect.net.DealerWebSocket
import com.music.wavr.desktop.connect.protocol.ConnectDeviceType
import com.music.wavr.desktop.connect.protocol.ConnectStateProto
import com.music.wavr.desktop.connect.protocol.JsonCodec
import com.music.wavr.desktop.connect.protocol.PutStateReason
import com.music.wavr.desktop.connect.protocol.TrackUri
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.ArrayDeque
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/**
 * Event-driven coordinator managing the Spotify Connect dealer connection, device presence
 * (`PutState`), cluster active-device tracking, and remote command dispatch through [ConnectHostControl].
 */
class ConnectSessionCoordinator(
    private val storage: ConnectStorage,
    private val tokenProvider: SpotifyTokenProvider,
    private val clientTokenClient: ClientTokenClient,
    private val clockElapsedMs: () -> Long = { System.nanoTime() / 1_000_000L },
    private val clockEpochMs: () -> Long = { System.currentTimeMillis() },
    private val softwareVersion: String = "1.0.0",
    private val displayName: String = "Spotishit",
    private val manufacturer: String = System.getProperty("os.name").orEmpty(),
    private val model: String = System.getProperty("os.arch").orEmpty(),
    private val isModeEnabled: () -> Boolean = { true },
    private val socketFactory: (String, String, DealerTransport.Listener) -> DealerTransport = { host, token, listener ->
        DealerWebSocket(host = host, accessToken = token, listener = listener, userAgent = "wavr/$softwareVersion")
    },
    private val httpClientFactory: (onRejected: (String, Int) -> Unit) -> ConnectHttpClient = { onRejected ->
        ConnectHttpClient(clientTokenClient = clientTokenClient, onAuthRejected = onRejected)
    },
    private val executor: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor { runnable ->
        Thread(runnable, "SpotishitConnectCoord").apply { isDaemon = true }
    },
    /**
     * True while the play count page (see `com.music.bitchord.data.spotify.SpotifyPlayMirror`) holds the
     * account's playback for the song Spotishit plays. This device then stays registered but does
     * not claim to be the active player, so the two never compete for the active slot.
     */
    private val mirrorHolds: () -> Boolean = { false },
    /** Device ids of the play count page. They belong to this phone and are never a takeover. */
    private val mirrorDeviceIds: () -> Set<String> = { emptySet() },
) {
    private data class ActivePlay(
        val trackId: String,
        val playbackIdHex: String,
        var contextUri: String,
        var snapshot: ConnectSnapshot,
        var positionTimestampMs: Long,
        var totalPlayedMs: Long,
        var lastPositionMs: Long,
        var lastPlaying: Boolean,
        var lastRendering: Boolean,
    )

    private data class SelectedRemoteTarget(
        val deviceId: String,
        val selectedAtMs: Long,
    )

    private val stateMachine = ConnectStateMachine()
    private val focusLossGuard = FocusLossGuard()
    private val logRing = ArrayDeque<String>(MAX_LOG_ENTRIES)

    private val deviceId: String = storage.getOrCreateDeviceId()
    private val observerId: String = storage.getOrCreateObserverId()
    private val sessionId: String = SharedPreferencesConnectStorage.randomHex(16)
    private val coreIds: Set<String> = setOf(deviceId, observerId)

    /** This phone's devices: its own Connect device, its observer and the play count page. */
    private val ownIds: Set<String>
        get() {
            val page = mirrorDeviceIds()
            return if (page.isEmpty()) coreIds else coreIds + page
        }

    private val httpClient: ConnectHttpClient = httpClientFactory { rejectedBearer, code ->
        executor.execute { handleHttpAuthRejection(rejectedBearer, code) }
    }

    @Volatile
    private var hostControl: ConnectHostControl? = null

    @Volatile
    private var onStatusChanged: ((ConnectStatus) -> Unit)? = null

    @Volatile
    private var lastClusterSnapshot: ClusterSnapshot? = null

    /**
     * Grows with every account change ([forgetAccountState]). A device list or cluster read
     * while it had an older value belongs to the previous account and is neither kept nor
     * returned.
     */
    private val accountMark = java.util.concurrent.atomic.AtomicLong(0L)

    /**
     * Held while [accountMark] is raised with the cluster cleared, and while a cluster or chosen
     * device read under a mark is kept, so nothing read for the previous account is kept after
     * [forgetAccountState] cleared it.
     */
    private val markLock = Any()

    /** Keeps [cluster] as the last cluster read when the account did not change since [mark]. */
    private fun keepCluster(mark: Long, cluster: ClusterSnapshot): Boolean = synchronized(markLock) {
        if (accountMark.get() != mark) return false
        lastClusterSnapshot = cluster
        true
    }

    /**
     * Forgets the devices of the account that was signed in: the last cluster read and the
     * remote device chosen from it, so another account never sees them, also not as the fallback
     * of a failed lookup. A token refresh of the same account does not call this, so the
     * cluster survives it. Called when the account data is retired (sign-in, sign-out, language
     * change; see `ConnectManager.init`).
     */
    fun forgetAccountState() {
        // The chosen device is cleared under the same lock as the mark, at once, so a device a
        // newer account chooses afterwards is never cleared by a delayed task (M45).
        synchronized(markLock) {
            accountMark.incrementAndGet()
            lastClusterSnapshot = null
            selectedRemote = null
        }
    }

    @Volatile
    private var currentStatus: ConnectStatus = ConnectStatus(
        ready = false,
        authenticated = false,
        statusText = "Waiting for playback",
        badgeLevel = ConnectBadgeLevel.NEUTRAL,
    )

    private var liveSocket: DealerTransport? = null
    private var screenInteractive: Boolean = true
    private var shutDown: Boolean = false

    private var activePlay: ActivePlay? = null
    private var isDeviceActive: Boolean = false
    private var activeSinceEpochMs: Long = 0L
    private var lastPutElapsedMs: Long = 0L

    /**
     * When this device last took the active slot for itself.
     *
     * The cluster snapshot that lands immediately after we register names
     * whatever was active a moment ago — usually Spotify's own app, if the
     * listener had it open — and reading that as a takeover is what made
     * Connect hand the device away seconds after it appeared. For a short
     * window after we claim the slot, a cluster naming another device is
     * that stale snapshot, not a transfer, so it is ignored and the device
     * stays ours. A deliberate transfer still lands after the window.
     */
    private var activeClaimedElapsedMs: Long = 0L

    /** How long after claiming the active slot a foreign cluster is ignored. */
    private val takeoverSettleMs: Long = 12_000L
    private var lastSampleElapsedMs: Long = 0L
    private var handedOff: Boolean = false
    private var putDirty: Boolean = false
    private var putMessageCounter: Int = 0
    private var lastCommandDeviceId: String? = null
    private var lastCommandId: Int = 0
    private var latestSnapshot: ConnectSnapshot? = null
    private var isRenderingLocally: Boolean = true
    @Volatile
    private var selectedRemote: SelectedRemoteTarget? = null
    private var lastClusterActiveDeviceId: String? = null
    private var lastClusterLogLine: String = ""
    private var lastClusterLogElapsedMs: Long = 0L

    private var retryFuture: ScheduledFuture<*>? = null
    private var debouncePutFuture: ScheduledFuture<*>? = null
    private var idleFuture: ScheduledFuture<*>? = null
    private var pingFuture: ScheduledFuture<*>? = null
    private var playingRefreshFuture: ScheduledFuture<*>? = null
    private var focusCheckFuture: ScheduledFuture<*>? = null
    private var authRetryFuture: ScheduledFuture<*>? = null

    fun initialize(
        control: ConnectHostControl?,
        initialScreenInteractive: Boolean = true,
        statusListener: ((ConnectStatus) -> Unit)? = null,
    ) {
        executor.execute {
            shutDown = false
            hostControl = control
            onStatusChanged = statusListener
            screenInteractive = initialScreenInteractive
            appendLog("connect initialized device=${deviceId.take(8)} enabled=${effectiveEnabled()}")
            evaluateConnection(clockElapsedMs())
        }
    }

    fun shutdown() {
        executor.execute {
            shutDown = true
            cancelAllTimers()
            if (isDeviceActive && stateMachine.state is DealerConnectionState.Connected) {
                sendPutState(PutStateReason.BECAME_INACTIVE, isActive = false)
            }
            isDeviceActive = false
            activePlay = null
            closeLiveSocket()
            releaseObserverAsync()
            hostControl = null
            onStatusChanged = null
            publishStatus()
        }
    }

    fun onAuthenticationOrModeChanged() {
        executor.execute {
            if (shutDown) return@execute
            tokenProvider.clearRejection()
            evaluateConnection(clockElapsedMs())
        }
    }

    fun queryStatus(): ConnectStatus = currentStatus

    /** wavr has its own now-playing UI; no Connect glyph is drawn for it. */
    fun miniPlayerOutput(): Int? = null

    fun onScreenStateChanged(interactive: Boolean) {
        executor.execute {
            if (shutDown || screenInteractive == interactive) return@execute
            screenInteractive = interactive
            if (!interactive) {
                cancelPlayingRefreshTimer()
            } else {
                reschedulePlayingRefreshIfNeeded(clockElapsedMs())
            }
        }
    }

    fun onPlaybackSnapshot(snapshot: ConnectSnapshot) {
        executor.execute {
            if (shutDown) return@execute
            handlePlaybackSnapshot(snapshot, clockElapsedMs())
        }
    }

    fun onPositionDiscontinuity(newPositionMs: Long, durationMs: Long) {
        executor.execute {
            if (shutDown) return@execute
            val current = latestSnapshot ?: return@execute
            val updated = current.copy(
                positionMs = newPositionMs.coerceAtLeast(0L),
                durationMs = if (durationMs > 0L) durationMs else current.durationMs,
            )
            handlePlaybackSnapshot(updated, clockElapsedMs())
        }
    }

    fun onQueueChanged(queueUris: List<String>, currentIndex: Int) {
        executor.execute {
            if (shutDown) return@execute
            val current = latestSnapshot ?: return@execute
            val updated = current.copy(queueUris = queueUris, queueIndex = currentIndex)
            handlePlaybackSnapshot(updated, clockElapsedMs())
        }
    }

    fun onAudioRenderingChanged(renderingLocally: Boolean) {
        executor.execute {
            if (shutDown) return@execute
            isRenderingLocally = renderingLocally
            activePlay?.let { play ->
                play.lastRendering = renderingLocally
            }
        }
    }

    /**
     * The play count page started or stopped holding the account's playback. While it holds, this
     * device reports itself inactive once; when it lets go, the current snapshot is applied again so
     * the device becomes the active player again while Spotishit plays.
     */
    fun onMirrorChanged() {
        executor.execute {
            if (shutDown) return@execute
            if (mirrorHolds()) {
                if (isDeviceActive) {
                    isDeviceActive = false
                    cancelIdleTimer()
                    cancelPlayingRefreshTimer()
                    // A state update that says "not active" (Spotify answers BECAME_INACTIVE with
                    // HTTP 422 while the device still has a current track).
                    if (stateMachine.state is DealerConnectionState.Connected) {
                        sendPutState(PutStateReason.PLAYER_STATE_CHANGED, isActive = false)
                    }
                    appendLog("play count page holds playback; device inactive")
                }
            } else {
                val snapshot = latestSnapshot
                if (snapshot != null) {
                    putDirty = true
                    handlePlaybackSnapshot(snapshot, clockElapsedMs())
                }
            }
            publishStatus()
        }
    }

    /**
     * A Spotify Connect player command that reached the play count page from another device. The
     * page runs it on itself; this runs the same command on Spotishit's player, so the song that is
     * heard follows it. No reply is sent: the page replies on its own connection. Commands sent by
     * this phone's devices, and a play of [ignoreTrackId] (the page's own start), are not repeated.
     */
    fun onMirrorCommand(dealerText: String, ignoreTrackId: String?) {
        executor.execute {
            if (shutDown) return@execute
            val frame = RemoteCommandParser.parseDealerFrame(dealerText) as? DealerFrame.Request ?: return@execute
            val envelope = frame.envelope
            if (envelope.sentByDeviceId != null && envelope.sentByDeviceId in ownIds) return@execute
            val current = try {
                latestSnapshot ?: hostControl?.currentSnapshot()
            } catch (_: Throwable) {
                latestSnapshot
            }
            val command = envelope.resolveCommand(current)
            if (command == null) {
                appendLog("play count page command endpoint=${envelope.endpoint} not handled")
                return@execute
            }
            if (ignoreTrackId != null &&
                (command.commandType == ConnectCommandType.PLAY || command.commandType == ConnectCommandType.TRANSFER) &&
                command.spotifyTrackId == ignoreTrackId
            ) {
                return@execute
            }
            val result = executeHostCommand(command)
            appendLog("play count page command endpoint=${envelope.endpoint} handled=${result.isSuccess}")
        }
    }

    /** Runs [command] on Spotishit's player to follow a change asked of the play count page. */
    fun onMirrorFollow(command: ConnectCommand) {
        executor.execute {
            if (shutDown) return@execute
            val result = executeHostCommand(command)
            appendLog("play count page state followed type=${command.commandType} handled=${result.isSuccess}")
        }
    }

    /**
     * Starts [trackId] at [positionMs] on the play count page's own device [pageDeviceId]. Unlike
     * [transferToRemote], the page is not remembered as a selected remote output, because the song
     * keeps playing on Spotishit's own player.
     */
    fun playOnMirrorDevice(pageDeviceId: String, trackId: String, positionMs: Long): ConnectResult {
        if (pageDeviceId.isBlank() || !TrackUri.isValidTrackId(trackId)) {
            return ConnectResult.failure("No page device or track")
        }
        val token = tokenProvider.currentToken()
            ?: return ConnectResult.failure("Spotify authentication required")
        val spclient = sendSpclientPlayCommand(token, pageDeviceId, trackId, positionMs)
        if (spclient.isSuccess) return spclient
        val webApi = sendWebApiTransfer(token, pageDeviceId, trackId, positionMs)
        return if (webApi.isSuccess) {
            webApi
        } else {
            webApi.copy(message = "command: ${spclient.message}; Web API: ${webApi.message}")
        }
    }

    fun setConnectEnabled(value: Boolean) {
        storage.setConnectEnabled(value)
        executor.execute {
            appendLog("setting connect_enabled=$value")
            evaluateConnection(clockElapsedMs())
        }
    }

    fun setDeviceTypePreference(value: String) {
        if (value.isBlank()) return
        storage.setDeviceTypePreference(value)
        executor.execute {
            if (stateMachine.state is DealerConnectionState.Connected) {
                sendPutState(PutStateReason.PLAYER_STATE_CHANGED, isActive = isDeviceActive && activePlay != null)
            }
        }
    }

    fun reconnectNow() {
        executor.execute {
            tokenProvider.clearRejection()
            val enabled = effectiveEnabled()
            val token = if (enabled) tokenProvider.currentToken()?.accessToken else null
            val effects = stateMachine.forceReconnect(
                enabled = enabled,
                token = token,
                nowMs = clockElapsedMs(),
            )
            applyConnectionEffects(effects)
            publishStatus()
        }
    }

    fun getRemoteDevices(): List<ConnectDevice> {
        if (!effectiveEnabled()) return emptyList()
        val mark = accountMark.get()
        val token = tokenProvider.currentToken() ?: return emptyList()
        val cluster = fetchObserverCluster(token)
        if (accountMark.get() != mark) return emptyList()
        if (cluster != null) {
            if (!keepCluster(mark, cluster)) return emptyList()
            return cluster.devices
        }
        return try {
            val response = httpClient.requestJson(
                method = "GET",
                url = "${ConnectHttpClient.WEB_API_PLAYER_BASE}/devices",
                token = token,
                includeClientToken = false,
            )
            if (accountMark.get() != mark) return emptyList()
            if (!response.isSuccess) return lastClusterSnapshot?.devices ?: emptyList()
            val root = JsonCodec.parseObjectOrNull(String(response.body, StandardCharsets.UTF_8)) ?: return emptyList()
            ClusterParser.parseWebApiDevices(root, ownIds)
        } catch (_: Throwable) {
            lastClusterSnapshot?.devices ?: emptyList()
        }
    }

    fun getActiveRemoteDevice(): ConnectDevice? {
        val devices = getRemoteDevices()
        val active = devices.firstOrNull { it.active }
        if (active != null) return active

        val token = tokenProvider.currentToken() ?: return null
        return try {
            val response = httpClient.requestJson(
                method = "GET",
                url = ConnectHttpClient.WEB_API_PLAYER_BASE,
                token = token,
                includeClientToken = false,
            )
            if (!response.isSuccess) return null
            val root = JsonCodec.parseObjectOrNull(String(response.body, StandardCharsets.UTF_8)) ?: return null
            val activeId = ClusterParser.parseWebApiActiveDeviceId(root) ?: return null
            if (activeId in ownIds) return null
            devices.firstOrNull { it.deviceId == activeId }
        } catch (_: Throwable) {
            null
        }
    }

    fun transferToRemote(
        deviceId: String,
        spotifyTrackId: String,
        positionMs: Long,
    ): ConnectResult {
        if (deviceId.isBlank()) {
            return ConnectResult.failure("Target deviceId must not be blank")
        }
        val mark = accountMark.get()
        val token = tokenProvider.currentToken()
            ?: return ConnectResult.failure("Spotify authentication required to transfer playback")

        val validTrackId = spotifyTrackId.takeIf { TrackUri.isValidTrackId(it) }
        val spclientError = sendSpclientPlayCommand(token, deviceId, validTrackId, positionMs)
        val resultError = if (spclientError.isSuccess) {
            spclientError
        } else {
            sendWebApiTransfer(token, deviceId, validTrackId, positionMs)
        }

        if (resultError.isSuccess) {
            // A transfer answered after an account change chose a device of the previous account.
            synchronized(markLock) {
                if (accountMark.get() == mark) {
                    selectedRemote = SelectedRemoteTarget(deviceId = deviceId, selectedAtMs = clockElapsedMs())
                }
            }
        }
        return resultError
    }

    fun pauseRemote(deviceId: String): ConnectResult {
        if (deviceId.isBlank()) {
            return ConnectResult.failure("Target deviceId must not be blank")
        }
        val token = tokenProvider.currentToken()
            ?: return ConnectResult.failure("Spotify authentication required")
        val spclientError = sendSpclientPauseCommand(token, deviceId)
        val resultError = if (spclientError.isSuccess) {
            spclientError
        } else {
            sendWebApiPause(token, deviceId)
        }
        if (resultError.isSuccess && selectedRemote?.deviceId == deviceId) {
            selectedRemote = null
        }
        return resultError
    }

    fun queryRemoteTrackPosition(spotifyTrackId: String): Long {
        val mark = accountMark.get()
        val token = tokenProvider.currentToken() ?: return 0L
        val cluster = fetchObserverCluster(token) ?: lastClusterSnapshot ?: return 0L
        if (!keepCluster(mark, cluster)) return 0L
        return cluster.estimateTrackPositionMs(spotifyTrackId, clockEpochMs())
    }

    fun logsSnapshot(): List<String> = synchronized(logRing) { logRing.toList() }

    private fun effectiveEnabled(): Boolean = storage.isConnectEnabled() && isModeEnabled()

    private fun evaluateConnection(nowMs: Long) {
        if (shutDown) return
        val enabled = effectiveEnabled()
        val token = if (enabled) tokenProvider.currentToken()?.accessToken else null
        val effects = stateMachine.evaluate(enabled = enabled, token = token, nowMs = nowMs)
        applyConnectionEffects(effects)
        publishStatus()
        // With no bearer the state machine settles in WaitingForAuth, whose only
        // effect is CancelRetry - no timer of its own. The cold-start mint can
        // miss (WebView timeout, then a minute of backoff), and without a retry
        // the manager parks for the rest of the process with nothing in the log.
        // Upstream re-arms on every mint; here it simply tries again shortly.
        if (enabled && token.isNullOrEmpty()) {
            if (authRetryFuture?.isDone != false) {
                authRetryFuture?.cancel(false)
                authRetryFuture = try {
                    executor.schedule(
                        { evaluateConnection(clockEpochMs()) },
                        AUTH_RETRY_MS,
                        TimeUnit.MILLISECONDS,
                    )
                } catch (_: Throwable) {
                    null
                }
            }
        } else {
            authRetryFuture?.cancel(false)
            authRetryFuture = null
        }
    }

    private fun applyConnectionEffects(effects: List<ConnectionEffect>) {
        for (effect in effects) {
            when (effect) {
                is ConnectionEffect.CancelRetry -> {
                    retryFuture?.cancel(false)
                    retryFuture = null
                }
                is ConnectionEffect.CloseSocket -> {
                    val connId = effect.sendInactiveConnectionId
                    if (connId != null && isDeviceActive) {
                        sendPutState(PutStateReason.BECAME_INACTIVE, isActive = false, explicitConnectionId = connId)
                    }
                    isDeviceActive = false
                    cancelConnectionScopedTimers()
                    closeLiveSocket()
                }
                is ConnectionEffect.OpenSocket -> {
                    closeLiveSocket()
                    val socket = socketFactory(effect.host, effect.token, socketListener)
                    liveSocket = socket
                    appendLog("dealer connecting host=${effect.host}")
                    socket.start()
                }
                is ConnectionEffect.ScheduleRetry -> {
                    cancelConnectionScopedTimers()
                    retryFuture?.cancel(false)
                    appendLog("dealer scheduled retry in ${effect.delayMs}ms")
                    retryFuture = executor.schedule({
                        if (!shutDown) evaluateConnection(clockElapsedMs())
                    }, effect.delayMs, TimeUnit.MILLISECONDS)
                }
                is ConnectionEffect.RegisterConnectDevice -> {
                    sendPutState(PutStateReason.NEW_DEVICE, isActive = isDeviceActive && activePlay != null)
                    startPingTimer()
                    reschedulePlayingRefreshIfNeeded(clockElapsedMs())
                }
            }
        }
    }

    private val socketListener = object : DealerTransport.Listener {
        override fun onMessage(source: DealerTransport, text: String) {
            executor.execute {
                if (shutDown || source !== liveSocket) return@execute
                handleDealerMessage(source, text)
            }
        }

        override fun onClosed(source: DealerTransport, reason: String) {
            executor.execute {
                if (source !== liveSocket) return@execute
                liveSocket = null
                cancelConnectionScopedTimers()
                if (shutDown) return@execute
                val effects = stateMachine.onSocketClosed(
                    reason = reason,
                    nowMs = clockElapsedMs(),
                    enabled = effectiveEnabled(),
                )
                appendLog("dealer closed reason=$reason")
                applyConnectionEffects(effects)
                publishStatus()
            }
        }
    }

    private fun handleDealerMessage(source: DealerTransport, text: String) {
        val now = clockElapsedMs()
        val frame = RemoteCommandParser.parseDealerFrame(text) ?: return
        when (frame) {
            is DealerFrame.ConnectionAssigned -> {
                val effects = stateMachine.onConnectionAssigned(frame.connectionId, now)
                appendLog("dealer connected id=${frame.connectionId.take(8)}")
                applyConnectionEffects(effects)
                publishStatus()
            }
            is DealerFrame.ClusterUpdate -> handleClusterUpdate(frame, now)
            is DealerFrame.Request -> handleRemoteRequest(source, frame, now)
            is DealerFrame.Logout -> {
                appendLog("Spotify requested Connect logout for this session")
                val effects = stateMachine.onLogout()
                applyConnectionEffects(effects)
                publishStatus()
            }
            is DealerFrame.Other -> Unit
        }
    }

    private fun handleClusterUpdate(frame: DealerFrame.ClusterUpdate, nowMs: Long) {
        val delta = ClusterParser.parseDealerCluster(frame.root) ?: return
        lastClusterActiveDeviceId = delta.activeDeviceId

        val foreignChanged = delta.changedDeviceIds.any { id -> id !in ownIds && !id.startsWith("hobs_") }
        if (foreignChanged) {
            focusLossGuard.onForeignClusterActivity(nowMs)
        }

        val activeLabel = when {
            delta.activeDeviceId.isNullOrEmpty() -> "none"
            else -> clusterLabel(delta.activeDeviceId, delta.deviceNames)
        }
        val changedLabels = delta.changedDeviceIds.joinToString(",") { id -> clusterLabel(id, delta.deviceNames) }
        val clusterLine = "Connect cluster reason=${delta.updateReason} active=$activeLabel changed=$changedLabels"
        if (clusterLine != lastClusterLogLine || nowMs - lastClusterLogElapsedMs > 60_000L || foreignChanged) {
            lastClusterLogLine = clusterLine
            lastClusterLogElapsedMs = nowMs
            appendLog(clusterLine)
        }

        val currentSelected = selectedRemote
        if (currentSelected != null && TakeoverGuard.shouldClearSelectedRemote(
                activeDeviceId = delta.activeDeviceId,
                selectedRemoteId = currentSelected.deviceId,
                selectedSinceMs = currentSelected.selectedAtMs,
                nowMs = nowMs,
            )
        ) {
            appendLog("clearing selected remote device; active moved")
            selectedRemote = null
        }

        if (TakeoverGuard.shouldPauseLocalOnClusterChange(
                activeDeviceId = delta.activeDeviceId,
                ownDeviceIds = ownIds,
                // While the play count page holds playback this device reports itself inactive,
                // yet the song still plays here, so a takeover by another device still pauses it.
                isLocallyActive = (isDeviceActive || mirrorHolds()) && activePlay != null,
                nowMs = nowMs,
                lastPutMs = lastPutElapsedMs,
            )
        ) {
            val settledFor = nowMs - activeClaimedElapsedMs
            if (settledFor in 0L until takeoverSettleMs) {
                // See [activeClaimedElapsedMs]: right after we take the slot the
                // cluster still describes the device that was active before us.
                // Spotishit stays put here, and so does wavr — no pause, no
                // handing the device over, and the presence keep-alive below
                // goes on asserting us.
                appendLog(
                    "ignoring a cluster takeover ${settledFor}ms after claiming the device " +
                        "(settle ${takeoverSettleMs}ms); staying active",
                )
                // Treated as a put of our own: we are asserting the device
                // right here, so the post-put grace starts now rather than
                // leaving the guard believing no put has ever happened.
                lastPutElapsedMs = nowMs
                reschedulePlayingRefreshIfNeeded(nowMs)
                return
            }
            appendLog("playback moved to another device; pausing local Spotishit")
            if (activePlay?.lastPlaying == true) {
                executeHostCommand(ConnectCommand(commandType = ConnectCommandType.PAUSE))
            }
            handedOff = true
            isDeviceActive = false
            cancelIdleTimer()
            cancelPlayingRefreshTimer()
            publishStatus()
        }
    }

    private fun clusterLabel(id: String, names: Map<String, String>): String {
        if (id in ownIds || id.startsWith("hobs_")) return "spotishit"
        val name = names[id]
        val prefix = id.take(6)
        return if (name.isNullOrEmpty()) prefix else "$name:$prefix"
    }

    private fun handleRemoteRequest(
        source: DealerTransport,
        frame: DealerFrame.Request,
        nowMs: Long,
    ) {
        val currentSnapshot = try {
            latestSnapshot ?: hostControl?.currentSnapshot()
        } catch (_: Throwable) {
            latestSnapshot
        }
        val envelope = frame.envelope
        val resolvedCommand = envelope.resolveCommand(currentSnapshot)
        lastCommandDeviceId = envelope.sentByDeviceId
        lastCommandId = envelope.messageId

        // A pick (PLAY) carries its position and paused state to the host, which applies both
        // when it starts the song; nothing is applied later from here, so a refused pick leaves
        // nothing behind.
        val handled = resolvedCommand != null && executeHostCommand(resolvedCommand).isSuccess

        appendLog("remote command endpoint=${envelope.endpoint} handled=$handled")
        val replyJson = RemoteCommandParser.buildReplyJson(envelope.key, handled)
        source.send(replyJson)
        if (handled) {
            putDirty = true
            scheduleDebouncedPut(DELAYED_COMMAND_PUT_MS)
        }
    }

    private fun executeHostCommand(command: ConnectCommand): ConnectResult {
        val control = hostControl ?: return ConnectResult.failure("Host playback control unavailable")
        return try {
            when (command.commandType) {
                ConnectCommandType.PLAY -> control.playWithContext(
                    command.contextUri, command.trackUri, command.queueIndex, command.positionMs, command.boolValue,
                )
                ConnectCommandType.TRANSFER -> control.transferPlayback(
                    command.targetDeviceId, command.trackUri, command.positionMs, command.boolValue,
                )
                ConnectCommandType.SET_SHUFFLE -> control.setShuffle(command.boolValue)
                ConnectCommandType.SET_REPEAT -> control.setRepeatMode(command.intValue)
                ConnectCommandType.ALIGN_QUEUE -> control.alignQueue(command.queueTrackUris, command.queueIndex)
                else -> control.executeRemoteCommand(command)
            }
        } catch (error: Throwable) {
            ConnectResult.failure(error.message ?: "Host playback command failed")
        }
    }

    private fun handlePlaybackSnapshot(snapshot: ConnectSnapshot, nowMs: Long) {
        latestSnapshot = snapshot
        val playing = snapshot.state == ConnectPlaybackState.PLAYING
        val trackId = snapshot.spotifyTrackId?.takeIf { TrackUri.isValidTrackId(it) }
            ?: TrackUri.extractTrackId(snapshot.trackUri)
        val reportable = snapshot.reportableToExternalSync && trackId != null

        if (!playing && snapshot.pauseReason == ConnectPauseReason.AUDIO_FOCUS_LOSS) {
            focusLossGuard.onAudioFocusLost(nowMs)
            scheduleFocusCheck()
        }

        val currentRemote = selectedRemote
        if (currentRemote != null && TakeoverGuard.shouldReleaseRemoteOnLocalResume(
                isLocalPlaying = playing && reportable,
                selectedRemoteId = currentRemote.deviceId,
                selectedSinceMs = currentRemote.selectedAtMs,
                nowMs = nowMs,
            )
        ) {
            selectedRemote = null
            pauseRemote(currentRemote.deviceId)
        }

        val elapsed = if (lastSampleElapsedMs == 0L) {
            0L
        } else {
            (nowMs - lastSampleElapsedMs).coerceIn(0L, 3_000L)
        }
        lastSampleElapsedMs = nowMs

        val currentPlay = activePlay
        val restarted = currentPlay != null &&
            currentPlay.lastPositionMs > 20_000L &&
            snapshot.positionMs < 3_000L &&
            snapshot.durationMs > 0L &&
            currentPlay.lastPositionMs >= snapshot.durationMs - 4_000L

        if (currentPlay != null && (!reportable || currentPlay.trackId != trackId || restarted)) {
            appendLog("local track ended track=${currentPlay.trackId}")
            activePlay = null
        }

        var newlyStarted = false
        if (reportable && activePlay == null && (playing || snapshot.positionMs > 0L)) {
            handedOff = false
            newlyStarted = true
            val resolvedTrackId = requireNotNull(trackId)
            val contextUri = resolveContextUri(snapshot, resolvedTrackId)
            activePlay = ActivePlay(
                trackId = resolvedTrackId,
                playbackIdHex = SharedPreferencesConnectStorage.randomHex(16),
                contextUri = contextUri,
                snapshot = snapshot,
                positionTimestampMs = clockEpochMs(),
                totalPlayedMs = 0L,
                lastPositionMs = snapshot.positionMs,
                lastPlaying = playing,
                lastRendering = isRenderingLocally && playing,
            )
            putDirty = true
            cancelIdleTimer()
        }

        val active = activePlay
        if (active != null) {
            if (!newlyStarted) {
                val renderingNow = isRenderingLocally && playing
                if (renderingNow && active.lastRendering) {
                    val delta = snapshot.positionMs - active.lastPositionMs
                    if (delta in 0L..(elapsed + 3_500L)) {
                        active.totalPlayedMs += minOf(elapsed, delta)
                    }
                }
                val expectedPos = active.lastPositionMs + if (active.lastPlaying) elapsed else 0L
                if (abs(snapshot.positionMs - expectedPos) > 3_500L && active.lastPositionMs > 0L) {
                    putDirty = true
                }
                if (playing != active.lastPlaying && !handedOff) {
                    putDirty = true
                }
                if (snapshot.shuffleEnabled != active.snapshot.shuffleEnabled ||
                    snapshot.repeatMode != active.snapshot.repeatMode ||
                    snapshot.queueIndex != active.snapshot.queueIndex
                ) {
                    putDirty = true
                }
                active.snapshot = snapshot
                active.contextUri = resolveContextUri(snapshot, active.trackId)
                active.positionTimestampMs = clockEpochMs()
                active.lastPositionMs = snapshot.positionMs
                val wasPlaying = active.lastPlaying
                active.lastPlaying = playing
                active.lastRendering = renderingNow
                if (handedOff && playing && !wasPlaying) {
                    handedOff = false
                    putDirty = true
                }
            }
            if (!isDeviceActive && !handedOff && !mirrorHolds()) {
                isDeviceActive = true
                activeSinceEpochMs = clockEpochMs()
                activeClaimedElapsedMs = clockElapsedMs()
                putDirty = true
            }
            cancelIdleTimer()
        } else {
            if (isDeviceActive && idleFuture == null) {
                idleFuture = executor.schedule({
                    if (shutDown) return@schedule
                    if (isDeviceActive && activePlay == null) {
                        isDeviceActive = false
                        idleFuture = null
                        sendPutState(PutStateReason.BECAME_INACTIVE, isActive = false)
                        reschedulePlayingRefreshIfNeeded(clockElapsedMs())
                        publishStatus()
                    }
                }, IDLE_INACTIVE_DELAY_MS, TimeUnit.MILLISECONDS)
            }
        }

        if (stateMachine.state is DealerConnectionState.Connected && putDirty) {
            scheduleDebouncedPut(DEBOUNCE_PUT_DELAY_MS)
        }
        reschedulePlayingRefreshIfNeeded(nowMs)
        publishStatus()
    }

    private fun resolveContextUri(snapshot: ConnectSnapshot, trackId: String): String {
        val extraContext = snapshot.contextUri?.trim()
        return if (!extraContext.isNullOrEmpty()) extraContext else "${TrackUri.TRACK_PREFIX}$trackId"
    }

    private fun scheduleDebouncedPut(delayMs: Long) {
        if (stateMachine.state !is DealerConnectionState.Connected) return
        val sinceLast = clockElapsedMs() - lastPutElapsedMs
        if (sinceLast >= DEBOUNCE_PUT_DELAY_MS && delayMs == DEBOUNCE_PUT_DELAY_MS) {
            debouncePutFuture?.cancel(false)
            debouncePutFuture = null
            sendPutState(PutStateReason.PLAYER_STATE_CHANGED, isActive = isDeviceActive && activePlay != null)
            return
        }
        debouncePutFuture?.cancel(false)
        debouncePutFuture = executor.schedule({
            debouncePutFuture = null
            if (!shutDown && putDirty && stateMachine.state is DealerConnectionState.Connected) {
                sendPutState(PutStateReason.PLAYER_STATE_CHANGED, isActive = isDeviceActive && activePlay != null)
            }
        }, delayMs, TimeUnit.MILLISECONDS)
    }

    private fun sendPutState(
        reason: PutStateReason,
        isActive: Boolean,
        explicitConnectionId: String? = null,
    ) {
        val connId = explicitConnectionId ?: (stateMachine.state as? DealerConnectionState.Connected)?.connectionId ?: return
        val token = tokenProvider.currentToken() ?: return
        putDirty = false
        lastPutElapsedMs = clockElapsedMs()

        val active = activePlay
        val nowEpoch = clockEpochMs()
        val descriptor = ConnectStateProto.DeviceDescriptor(
            deviceId = deviceId,
            sessionId = sessionId,
            displayName = displayName,
            clientId = ClientTokenClient.DEFAULT_WEB_CLIENT_ID,
            softwareVersion = softwareVersion,
            deviceType = ConnectDeviceType.fromPreference(storage.getDeviceTypePreference()),
            manufacturer = manufacturer,
            model = model,
        )
        val activeState = if (isActive && active != null) {
            ConnectStateProto.ActivePlayerState(
                snapshot = active.snapshot,
                trackId = active.trackId,
                playbackIdHex = active.playbackIdHex,
                contextUri = active.contextUri,
                positionTimestampMs = active.positionTimestampMs,
                activeSinceMs = activeSinceEpochMs,
                totalPlayedMs = active.totalPlayedMs,
            )
        } else {
            null
        }
        val payload = ConnectStateProto.buildPutState(
            device = descriptor,
            reason = reason,
            messageId = ++putMessageCounter,
            nowMs = nowEpoch,
            isActive = isActive && activeState != null,
            playerState = activeState,
            lastCommandDeviceId = lastCommandDeviceId,
            lastCommandId = lastCommandId,
        )

        val url = "${ConnectHttpClient.SPCLIENT_BASE}connect-state/v1/devices/$deviceId"
        try {
            val response = httpClient.requestProtobuf(
                method = "PUT",
                url = url,
                token = token,
                body = payload,
                connectionId = connId,
            )
            if (response.isSuccess) {
                val activeDevice = ConnectStateProto.parseActiveDeviceId(response.body)
                appendLog(
                    "PutState ${reason.label} ok active=$isActive clusterActive=" +
                        when {
                            activeDevice == null -> "none"
                            activeDevice == deviceId -> "self"
                            else -> "other"
                        },
                )
                if (reason == PutStateReason.NEW_DEVICE) appendLog("device registered")
            } else {
                appendLog("PutState ${reason.label} HTTP ${response.code}")
            }
        } catch (error: Throwable) {
            appendLog("PutState ${reason.label} failed ${error.javaClass.simpleName}")
        }
    }

    private fun startPingTimer() {
        pingFuture?.cancel(false)
        pingFuture = executor.scheduleWithFixedDelay({
            if (!shutDown && stateMachine.state is DealerConnectionState.Connected) {
                liveSocket?.send("{\"type\":\"ping\"}")
            }
        }, DEALER_PING_INTERVAL_MS, DEALER_PING_INTERVAL_MS, TimeUnit.MILLISECONDS)
    }

    /**
     * Keeps this device's Connect presence fresh.
     *
     * Not only while it is the active player: a device that has handed playback
     * to another one stops sending anything at all, and Spotify's cluster entry
     * for it then expires — the device vanishes from every other app's list and
     * does not come back until something re-registers it. That is what a device
     * log showed after a takeover: pause in Spotify, resume in wavr, open Spotify
     * again, and this phone is no longer a device there at all.
     *
     * So the refresh is a presence keep-alive while the dealer is up, and it says
     * what is actually true: active only while this phone is the one playing.
     */
    private fun reschedulePlayingRefreshIfNeeded(nowMs: Long) {
        val shouldKeepAlive = !shutDown &&
            screenInteractive &&
            stateMachine.state is DealerConnectionState.Connected
        if (!shouldKeepAlive) {
            cancelPlayingRefreshTimer()
            return
        }
        if (playingRefreshFuture != null && !playingRefreshFuture!!.isCancelled) return
        val initialDelay = (ACTIVE_REFRESH_INTERVAL_MS - (nowMs - lastPutElapsedMs)).coerceIn(1_000L, ACTIVE_REFRESH_INTERVAL_MS)
        playingRefreshFuture = executor.scheduleWithFixedDelay({
            if (!shutDown && screenInteractive &&
                stateMachine.state is DealerConnectionState.Connected
            ) {
                // Inactive but present: the entry stays in every device list, and
                // a resume here re-asserts it as active on the very next snapshot.
                sendPutState(
                    PutStateReason.PLAYER_STATE_CHANGED,
                    isActive = isDeviceActive && !handedOff && activePlay != null,
                )
            } else {
                cancelPlayingRefreshTimer()
            }
        }, initialDelay, ACTIVE_REFRESH_INTERVAL_MS, TimeUnit.MILLISECONDS)
    }

    private fun scheduleFocusCheck() {
        focusCheckFuture?.cancel(false)
        focusCheckFuture = executor.schedule({
            if (shutDown) return@schedule
            val connectPlaying = isDeviceActive && activePlay?.lastPlaying == true && !handedOff
            val otherAudio = hostControl?.isOtherAudioActive() == true
            if (focusLossGuard.evaluateResume(clockElapsedMs(), connectPlaying, otherAudioActive = otherAudio)) {
                appendLog("resuming playback after transient audio focus loss")
                executeHostCommand(ConnectCommand(commandType = ConnectCommandType.RESUME))
            }
        }, FocusLossGuard.FOCUS_CHECK_DELAY_MS, TimeUnit.MILLISECONDS)
    }

    private fun handleHttpAuthRejection(rejectedBearer: String, code: Int) {
        if (shutDown) return
        appendLog("HTTP $code auth rejected")
        tokenProvider.markRejected(rejectedBearer)
        val refreshed = tokenProvider.refreshToken(rejectedBearer)
        if (refreshed != null && refreshed.accessToken != rejectedBearer) {
            evaluateConnection(clockElapsedMs())
            return
        }
        val effects = stateMachine.onAuthRejected()
        applyConnectionEffects(effects)
        publishStatus()
    }

    private fun fetchObserverCluster(token: SpotifyToken): ClusterSnapshot? {
        val connId = (stateMachine.state as? DealerConnectionState.Connected)?.connectionId
        val body = "{\"member_type\":\"CONNECT_STATE\",\"device\":{\"device_info\":{\"capabilities\":{\"can_be_player\":false,\"hidden\":true,\"needs_full_player_state\":true}}}}"
        val url = "${ConnectHttpClient.SPCLIENT_BASE}connect-state/v1/devices/$observerId"
        return try {
            val response = httpClient.requestJson(
                method = "PUT",
                url = url,
                token = token,
                jsonBody = body,
                connectionId = connId,
            )
            if (!response.isSuccess) return null
            val root = JsonCodec.parseObjectOrNull(String(response.body, StandardCharsets.UTF_8)) ?: return null
            ClusterParser.parseObserverSnapshot(root, ownIds)
        } catch (_: Throwable) {
            null
        }
    }

    private fun releaseObserverAsync() {
        val token = tokenProvider.currentToken() ?: return
        val connId = (stateMachine.state as? DealerConnectionState.Connected)?.connectionId
        val url = "${ConnectHttpClient.SPCLIENT_BASE}connect-state/v1/devices/$observerId"
        try {
            httpClient.requestJson(method = "DELETE", url = url, token = token, connectionId = connId)
        } catch (_: Throwable) {
        }
    }

    private fun sendSpclientPlayCommand(
        token: SpotifyToken,
        targetDeviceId: String,
        trackId: String?,
        positionMs: Long,
    ): ConnectResult {
        val connId = (stateMachine.state as? DealerConnectionState.Connected)?.connectionId
        val commandObj = if (trackId != null) {
            val uri = "${TrackUri.TRACK_PREFIX}$trackId"
            val options = mutableMapOf<String, Any?>(
                "license" to "on-demand",
                "skip_to" to JsonCodec.obj("track_uri" to uri),
                "player_options_override" to JsonCodec.obj(),
            )
            if (positionMs > 1_500L) {
                options["seek_to"] = positionMs
            }
            JsonCodec.obj(
                "endpoint" to "play",
                "context" to JsonCodec.obj("uri" to uri, "url" to "context://$uri", "metadata" to JsonCodec.obj()),
                "play_origin" to JsonCodec.obj("feature_identifier" to "spotishit", "feature_version" to "connect"),
                "options" to JsonCodec.obj(*options.map { it.key to it.value }.toTypedArray()),
            )
        } else {
            JsonCodec.obj("endpoint" to "transfer")
        }
        val url = "${ConnectHttpClient.SPCLIENT_BASE}connect-state/v1/player/command/from/$observerId/to/$targetDeviceId"
        val payload = JsonCodec.stringify(JsonCodec.obj("command" to commandObj))
        return executeControlHttp(method = "POST", url = url, token = token, body = payload, connId = connId, includeClientToken = true)
    }

    private fun sendWebApiTransfer(
        token: SpotifyToken,
        targetDeviceId: String,
        trackId: String?,
        positionMs: Long,
    ): ConnectResult {
        val encoded = URLEncoder.encode(targetDeviceId, StandardCharsets.UTF_8.name())
        return if (trackId != null) {
            val body = JsonCodec.stringify(
                JsonCodec.obj(
                    "uris" to JsonCodec.arr("${TrackUri.TRACK_PREFIX}$trackId"),
                    "position_ms" to positionMs.coerceAtLeast(0L),
                ),
            )
            executeControlHttp(
                method = "PUT",
                url = "${ConnectHttpClient.WEB_API_PLAYER_BASE}/play?device_id=$encoded",
                token = token,
                body = body,
                connId = null,
                includeClientToken = false,
            )
        } else {
            val body = JsonCodec.stringify(
                JsonCodec.obj(
                    "device_ids" to JsonCodec.arr(targetDeviceId),
                    "play" to true,
                ),
            )
            executeControlHttp(
                method = "PUT",
                url = ConnectHttpClient.WEB_API_PLAYER_BASE,
                token = token,
                body = body,
                connId = null,
                includeClientToken = false,
            )
        }
    }

    private fun sendSpclientPauseCommand(token: SpotifyToken, targetDeviceId: String): ConnectResult {
        val connId = (stateMachine.state as? DealerConnectionState.Connected)?.connectionId
        val url = "${ConnectHttpClient.SPCLIENT_BASE}connect-state/v1/player/command/from/$observerId/to/$targetDeviceId"
        val body = JsonCodec.stringify(JsonCodec.obj("command" to JsonCodec.obj("endpoint" to "pause")))
        return executeControlHttp(method = "POST", url = url, token = token, body = body, connId = connId, includeClientToken = true)
    }

    private fun sendWebApiPause(token: SpotifyToken, targetDeviceId: String): ConnectResult {
        val encoded = URLEncoder.encode(targetDeviceId, StandardCharsets.UTF_8.name())
        return executeControlHttp(
            method = "PUT",
            url = "${ConnectHttpClient.WEB_API_PLAYER_BASE}/pause?device_id=$encoded",
            token = token,
            body = "",
            connId = null,
            includeClientToken = false,
        )
    }

    private fun executeControlHttp(
        method: String,
        url: String,
        token: SpotifyToken,
        body: String?,
        connId: String?,
        includeClientToken: Boolean,
    ): ConnectResult {
        return try {
            val response = httpClient.requestJson(
                method = method,
                url = url,
                token = token,
                jsonBody = body,
                connectionId = connId,
                includeClientToken = includeClientToken,
            )
            when {
                response.isSuccess -> ConnectResult.ok()
                response.code == 401 || response.code == 403 -> ConnectResult.failure(
                    "Spotify authorization required (HTTP ${response.code})",
                )
                response.code == 429 -> ConnectResult.failure(
                    "Rate limited by Spotify Connect",
                    retryable = true,
                    retryAfterMs = response.retryAfterSeconds.coerceAtLeast(1L) * 1000L,
                )
                response.code == 404 -> ConnectResult.failure("Remote device not found")
                else -> ConnectResult.failure(
                    "Connect command failed (HTTP ${response.code})",
                    retryable = response.code >= 500,
                )
            }
        } catch (error: Throwable) {
            ConnectResult.failure(error.message ?: "Network failure", retryable = true)
        }
    }

    private fun publishStatus() {
        val next = computeConnectStatus()
        if (next == currentStatus) return
        currentStatus = next
        onStatusChanged?.invoke(next)
    }

    private fun computeConnectStatus(): ConnectStatus {
        val snapshot = latestSnapshot
        val connState = stateMachine.state
        val ready = connState is DealerConnectionState.Connected
        val authenticated = tokenProvider.currentToken() != null &&
            connState !is DealerConnectionState.WaitingForAuth &&
            connState !is DealerConnectionState.LoggedOut

        val (text, badge) = when (connState) {
            is DealerConnectionState.Disabled -> "Off" to ConnectBadgeLevel.NEUTRAL
            is DealerConnectionState.WaitingForAuth -> connState.reason to ConnectBadgeLevel.WARN
            is DealerConnectionState.LoggedOut -> "Signed out for this session" to ConnectBadgeLevel.WARN
            is DealerConnectionState.Connecting -> "Connecting to Spotify" to ConnectBadgeLevel.NEUTRAL
            is DealerConnectionState.BackoffWaiting -> "Reconnecting to Spotify" to ConnectBadgeLevel.WARN
            is DealerConnectionState.Connected -> {
                val reportable = snapshot != null &&
                    snapshot.reportableToExternalSync &&
                    (snapshot.spotifyTrackId != null || TrackUri.extractTrackId(snapshot.trackUri) != null)
                when {
                    handedOff -> "Playback moved to another device" to ConnectBadgeLevel.OK
                    snapshot != null && !snapshot.reportableToExternalSync && snapshot.trackUri != null ->
                        "Playing from ${snapshot.providerLabel.ifBlank { "external source" }} · not shared" to ConnectBadgeLevel.NEUTRAL
                    !reportable -> "Connected · Ready for Connect playback" to ConnectBadgeLevel.OK
                    activePlay?.lastPlaying == true -> "Playing on Spotify as $displayName" to ConnectBadgeLevel.OK
                    else -> "Paused on Spotify as $displayName" to ConnectBadgeLevel.OK
                }
            }
        }

        val label = if (ready && activePlay != null) displayName else null
        return ConnectStatus(
            ready = ready,
            authenticated = authenticated,
            statusText = text,
            nowPlayingLabel = label,
            badgeLevel = badge,
        )
    }

    private fun closeLiveSocket() {
        liveSocket?.close()
        liveSocket = null
    }

    private fun cancelIdleTimer() {
        idleFuture?.cancel(false)
        idleFuture = null
    }

    private fun cancelPlayingRefreshTimer() {
        playingRefreshFuture?.cancel(false)
        playingRefreshFuture = null
    }

    private fun cancelConnectionScopedTimers() {
        pingFuture?.cancel(false)
        pingFuture = null
        debouncePutFuture?.cancel(false)
        debouncePutFuture = null
        cancelIdleTimer()
        cancelPlayingRefreshTimer()
    }

    private fun cancelAllTimers() {
        retryFuture?.cancel(false)
        retryFuture = null
        focusCheckFuture?.cancel(false)
        focusCheckFuture = null
        authRetryFuture?.cancel(false)
        authRetryFuture = null
        cancelConnectionScopedTimers()
    }

    private fun appendLog(line: String) {
        val formatted = String.format(Locale.US, "%tT %s", clockEpochMs(), line)
        synchronized(logRing) {
            logRing.addLast(formatted)
            while (logRing.size > MAX_LOG_ENTRIES) {
                logRing.removeFirst()
            }
        }
        // Every line reaches TrackLog. This used to be a whitelist with an
        // `else -> null`, so the lines that explain a failure - "dealer closed
        // reason", "PutState NEW_DEVICE HTTP 403", "HTTP 401 auth rejected" -
        // were the exact ones a device log never showed.
        try {
            com.music.bitchord.data.TrackLog.i(
                "WavrConnect",
                String.format(Locale.US, "%tT %s", clockEpochMs(), line),
            )
        } catch (_: Throwable) {
        }
    }

    companion object {
        const val DEBOUNCE_PUT_DELAY_MS: Long = 400L
        const val DELAYED_COMMAND_PUT_MS: Long = 600L
        const val IDLE_INACTIVE_DELAY_MS: Long = 10_000L
        const val DEALER_PING_INTERVAL_MS: Long = 30_000L
        const val ACTIVE_REFRESH_INTERVAL_MS: Long = 45_000L
        const val AUTH_RETRY_MS: Long = 15_000L
        private const val MAX_LOG_ENTRIES = 60
    }
}
