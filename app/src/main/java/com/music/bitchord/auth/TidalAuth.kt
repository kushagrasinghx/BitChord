package com.music.bitchord.auth

import com.music.bitchord.data.sources.tidal.TidalAuthApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import java.io.IOException

/** Non-secret view of the signed-in Tidal account. */
data class TidalAccountState(
    val isSignedIn: Boolean = false,
    val countryCode: String? = null,
    /** Incremented on sign-in and sign-out so observers re-check the source. */
    val authRevision: Int = 0,
)

/**
 * Process-wide Tidal account state backed by [AuthStore].
 *
 * Only the refresh token is stored, wrapped by [EncryptedPrefs]. Access tokens
 * are exchanged on demand and kept in memory by
 * [com.music.bitchord.data.sources.tidal.TidalClient].
 */
object TidalAuth {

    @Volatile
    private var store: AuthStore? = null

    private val _state = MutableStateFlow(TidalAccountState())
    val state: StateFlow<TidalAccountState> = _state.asStateFlow()

    val isSignedIn: Boolean get() = _state.value.isSignedIn

    val refreshToken: String?
        get() = store?.tidalRefreshToken?.trim()?.takeIf { it.isNotEmpty() }

    fun init(authStore: AuthStore) {
        store = authStore
        _state.value = TidalAccountState(
            isSignedIn = !refreshToken.isNullOrEmpty(),
            countryCode = authStore.tidalCountryCode?.takeIf { it.isNotBlank() },
        )
    }

    suspend fun beginLogin(): Result<TidalAuthApi.DeviceLogin> = withContext(Dispatchers.IO) {
        try {
            val login = TidalAuthApi.beginDeviceAuth()
            if (login != null) {
                Result.success(login)
            } else {
                Result.failure(IllegalStateException("Tidal did not return a sign-in code"))
            }
        } catch (_: IOException) {
            Result.failure(IllegalStateException("Could not reach Tidal"))
        }
    }

    suspend fun pollLogin(deviceCode: String): TidalAuthApi.PollResult = withContext(Dispatchers.IO) {
        TidalAuthApi.pollDevice(deviceCode)
    }

    fun saveSession(refreshToken: String) {
        val authStore = store ?: return
        val token = refreshToken.trim().takeIf { it.isNotEmpty() } ?: return
        authStore.tidalRefreshToken = token
        authStore.tidalCountryCode = null
        authStore.tidalUserId = null
        _state.update { current ->
            TidalAccountState(isSignedIn = true, countryCode = null, authRevision = current.authRevision + 1)
        }
    }

    /** Records non-secret account metadata after a successful Tidal session check. */
    fun updateAccount(countryCode: String?, userId: String? = null) {
        val authStore = store ?: return
        if (!countryCode.isNullOrBlank()) authStore.tidalCountryCode = countryCode
        if (!userId.isNullOrBlank()) authStore.tidalUserId = userId
        val signedIn = !refreshToken.isNullOrEmpty()
        _state.update { current ->
            current.copy(
                isSignedIn = signedIn,
                countryCode = countryCode?.takeIf { it.isNotBlank() } ?: current.countryCode,
            )
        }
    }

    fun signOut() {
        store?.clearTidalSession()
        _state.update { current ->
            TidalAccountState(isSignedIn = false, countryCode = null, authRevision = current.authRevision + 1)
        }
    }
}
