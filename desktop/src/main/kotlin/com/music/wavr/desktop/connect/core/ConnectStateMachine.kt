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
package com.music.wavr.desktop.connect.core

import kotlin.math.min

sealed class DealerConnectionState {
    data object Disabled : DealerConnectionState()
    data class WaitingForAuth(val reason: String = "Waiting for Spotify authentication") : DealerConnectionState()
    data class Connecting(
        val hostIndex: Int,
        val host: String,
        val token: String,
        val failures: Int,
    ) : DealerConnectionState()
    data class Connected(
        val hostIndex: Int,
        val host: String,
        val connectionId: String,
        val token: String,
        val connectedAtMs: Long,
    ) : DealerConnectionState()
    data class BackoffWaiting(
        val failures: Int,
        val hostIndex: Int,
        val retryAtMs: Long,
        val delayMs: Long,
        val lastReason: String,
    ) : DealerConnectionState()
    data object LoggedOut : DealerConnectionState()
}

sealed class ConnectionEffect {
    data class OpenSocket(val host: String, val token: String) : ConnectionEffect()
    data class CloseSocket(val sendInactiveConnectionId: String? = null) : ConnectionEffect()
    data class ScheduleRetry(val delayMs: Long, val retryAtMs: Long) : ConnectionEffect()
    data class RegisterConnectDevice(val connectionId: String) : ConnectionEffect()
    data object CancelRetry : ConnectionEffect()
}

/**
 * Pure, deterministic state machine governing dealer WebSocket connection lifecycle,
 * host failover, and exponential backoff.
 */
class ConnectStateMachine(
    private val hosts: List<String> = DEFAULT_DEALER_HOSTS,
) {
    init {
        require(hosts.isNotEmpty()) { "At least one dealer host must be configured" }
    }

    var state: DealerConnectionState = DealerConnectionState.Disabled
        private set

    fun evaluate(enabled: Boolean, token: String?, nowMs: Long): List<ConnectionEffect> {
        if (!enabled) {
            return transitionToDisabled()
        }
        val cleanToken = token?.trim().orEmpty()
        if (cleanToken.isEmpty()) {
            return transitionToWaitingForAuth("Waiting for Spotify authentication")
        }

        return when (val current = state) {
            is DealerConnectionState.Disabled,
            is DealerConnectionState.WaitingForAuth -> {
                openSocket(hostIndex = 0, token = cleanToken, failures = 0)
            }
            is DealerConnectionState.LoggedOut -> emptyList()
            is DealerConnectionState.Connecting -> {
                if (current.token != cleanToken) {
                    listOf(ConnectionEffect.CloseSocket()) +
                        openSocket(hostIndex = current.hostIndex, token = cleanToken, failures = 0)
                } else {
                    emptyList()
                }
            }
            is DealerConnectionState.Connected -> {
                if (current.token != cleanToken) {
                    listOf(ConnectionEffect.CloseSocket(sendInactiveConnectionId = current.connectionId)) +
                        openSocket(hostIndex = current.hostIndex, token = cleanToken, failures = 0)
                } else {
                    emptyList()
                }
            }
            is DealerConnectionState.BackoffWaiting -> {
                if (nowMs >= current.retryAtMs) {
                    openSocket(hostIndex = current.hostIndex, token = cleanToken, failures = current.failures)
                } else {
                    emptyList()
                }
            }
        }
    }

    fun onConnectionAssigned(connectionId: String, nowMs: Long): List<ConnectionEffect> {
        val cleanId = connectionId.trim()
        if (cleanId.isEmpty()) return emptyList()
        val current = state as? DealerConnectionState.Connecting ?: return emptyList()
        state = DealerConnectionState.Connected(
            hostIndex = current.hostIndex,
            host = current.host,
            connectionId = cleanId,
            token = current.token,
            connectedAtMs = nowMs,
        )
        return listOf(ConnectionEffect.RegisterConnectDevice(cleanId))
    }

    fun onSocketClosed(reason: String, nowMs: Long, enabled: Boolean): List<ConnectionEffect> {
        if (!enabled) {
            state = DealerConnectionState.Disabled
            return listOf(ConnectionEffect.CancelRetry)
        }
        if (state is DealerConnectionState.LoggedOut || state is DealerConnectionState.WaitingForAuth) {
            return emptyList()
        }
        val hadConnection = state is DealerConnectionState.Connected
        val prevFailures = when (val current = state) {
            is DealerConnectionState.Connecting -> current.failures
            is DealerConnectionState.BackoffWaiting -> current.failures
            else -> 0
        }
        val prevHostIndex = when (val current = state) {
            is DealerConnectionState.Connecting -> current.hostIndex
            is DealerConnectionState.Connected -> current.hostIndex
            is DealerConnectionState.BackoffWaiting -> current.hostIndex
            else -> 0
        }
        val nextFailures = if (hadConnection) 1 else prevFailures + 1
        val nextHostIndex = if (hadConnection) prevHostIndex else (prevHostIndex + 1) % hosts.size
        val delayMs = computeBackoffDelayMs(nextFailures)
        val retryAtMs = nowMs + delayMs
        state = DealerConnectionState.BackoffWaiting(
            failures = nextFailures,
            hostIndex = nextHostIndex,
            retryAtMs = retryAtMs,
            delayMs = delayMs,
            lastReason = reason,
        )
        return listOf(ConnectionEffect.ScheduleRetry(delayMs = delayMs, retryAtMs = retryAtMs))
    }

    fun onLogout(): List<ConnectionEffect> {
        val outgoingConnId = (state as? DealerConnectionState.Connected)?.connectionId
        state = DealerConnectionState.LoggedOut
        return listOf(
            ConnectionEffect.CancelRetry,
            ConnectionEffect.CloseSocket(sendInactiveConnectionId = outgoingConnId),
        )
    }

    fun onAuthRejected(): List<ConnectionEffect> =
        transitionToWaitingForAuth("Refreshing Spotify authentication")

    fun forceReconnect(enabled: Boolean, token: String?, nowMs: Long): List<ConnectionEffect> {
        val effects = mutableListOf<ConnectionEffect>(ConnectionEffect.CancelRetry)
        val current = state
        if (current is DealerConnectionState.Connected) {
            effects.add(ConnectionEffect.CloseSocket(sendInactiveConnectionId = current.connectionId))
        } else if (current is DealerConnectionState.Connecting) {
            effects.add(ConnectionEffect.CloseSocket())
        }
        state = DealerConnectionState.WaitingForAuth("Reconnecting")
        effects.addAll(evaluate(enabled = enabled, token = token, nowMs = nowMs))
        return effects
    }

    private fun transitionToDisabled(): List<ConnectionEffect> {
        val current = state
        if (current is DealerConnectionState.Disabled) return emptyList()
        val closeNeeded = current is DealerConnectionState.Connected || current is DealerConnectionState.Connecting
        val outgoingConnId = (current as? DealerConnectionState.Connected)?.connectionId
        state = DealerConnectionState.Disabled
        return buildList {
            add(ConnectionEffect.CancelRetry)
            if (closeNeeded) add(ConnectionEffect.CloseSocket(sendInactiveConnectionId = outgoingConnId))
        }
    }

    private fun transitionToWaitingForAuth(reason: String): List<ConnectionEffect> {
        val current = state
        val closeNeeded = current is DealerConnectionState.Connected || current is DealerConnectionState.Connecting
        val outgoingConnId = (current as? DealerConnectionState.Connected)?.connectionId
        state = DealerConnectionState.WaitingForAuth(reason)
        return buildList {
            add(ConnectionEffect.CancelRetry)
            if (closeNeeded) add(ConnectionEffect.CloseSocket(sendInactiveConnectionId = outgoingConnId))
        }
    }

    private fun openSocket(hostIndex: Int, token: String, failures: Int): List<ConnectionEffect> {
        val normalizedIndex = ((hostIndex % hosts.size) + hosts.size) % hosts.size
        val host = hosts[normalizedIndex]
        state = DealerConnectionState.Connecting(
            hostIndex = normalizedIndex,
            host = host,
            token = token,
            failures = failures,
        )
        return listOf(
            ConnectionEffect.CancelRetry,
            ConnectionEffect.OpenSocket(host = host, token = token),
        )
    }

    companion object {
        val DEFAULT_DEALER_HOSTS: List<String> = listOf(
            "dealer.g2.spotify.com",
            "dealer.spotify.com",
        )

        const val BASE_BACKOFF_MS: Long = 3_000L
        const val MAX_BACKOFF_MS: Long = 300_000L
        const val MAX_BACKOFF_SHIFT: Int = 7

        fun computeBackoffDelayMs(failures: Int): Long {
            val clamped = failures.coerceIn(0, MAX_BACKOFF_SHIFT)
            return min(MAX_BACKOFF_MS, BASE_BACKOFF_MS * (1L shl clamped))
        }
    }
}
