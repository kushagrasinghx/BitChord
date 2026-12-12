package com.music.bitchord.data

import android.content.Context
import android.content.SharedPreferences
import java.security.MessageDigest
import java.util.UUID

/** Records an uncertain transfer before its first network request, even if the sheet closes. */
internal class LocalUploadRecovery(
    private val preferences: SharedPreferences,
    listenerKey: String,
    localUri: String,
) {
    constructor(context: Context, listenerKey: String, localUri: String) : this(
        context.applicationContext.getSharedPreferences("private_audio_upload_attempts", Context.MODE_PRIVATE),
        listenerKey,
        localUri,
    )
    private val key = MessageDigest.getInstance("SHA-256")
        .digest("$listenerKey\u0000$localUri".encodeToByteArray())
        .joinToString("") { "%02x".format(it) }

    data class Attempt(val id: String, val previousIds: Set<String>, val status: Status)

    enum class Status { SENDING, SENT, CONFLICT }

    fun read(): Attempt? = synchronized(lock) {
        val id = preferences.getString("$key.id", null) ?: return@synchronized null
        val status = when (preferences.getString("$key.status", null)) {
            Status.SENT.name -> Status.SENT
            Status.CONFLICT.name -> Status.CONFLICT
            else -> Status.SENDING
        }
        Attempt(id, preferences.getStringSet("$key.previous", null).orEmpty().toSet(), status)
    }

    fun start(previous: Attempt?, previousIds: Set<String>): Attempt = synchronized(lock) {
        check(read() == previous) { "A different upload attempt is already recorded" }
        val attempt = Attempt(UUID.randomUUID().toString(), previousIds, Status.SENDING)
        check(preferences.edit()
            .putString("$key.id", attempt.id)
            .putStringSet("$key.previous", attempt.previousIds)
            .putString("$key.status", attempt.status.name)
            .commit()) { "Could not save the upload attempt" }
        attempt
    }

    fun finish(attempt: Attempt, status: Status) = synchronized(lock) {
        if (read()?.id == attempt.id) {
            // If this write fails, the saved SENDING status still prevents an implicit resend.
            preferences.edit().putString("$key.status", status.name).apply()
        }
    }

    private companion object {
        val lock = Any()
    }
}
