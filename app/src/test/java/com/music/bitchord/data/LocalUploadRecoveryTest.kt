package com.music.bitchord.data

import android.content.SharedPreferences
import java.lang.reflect.Proxy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class LocalUploadRecoveryTest {
    private val preferences = fakePreferences()
    private val file = "content://media/audio/42"

    @Test
    fun incompleteAttemptIsRecoveredAfterReopening() {
        val initial = LocalUploadRecovery(preferences, "account:profile", file)
        val attempt = initial.start(null, setOf("older-upload"))

        val reopened = LocalUploadRecovery(preferences, "account:profile", file)
        assertEquals(attempt, reopened.read())
        assertEquals(LocalUploadRecovery.Status.SENDING, reopened.read()?.status)
        assertEquals(setOf("older-upload"), reopened.read()?.previousIds)
        assertThrows(IllegalStateException::class.java) {
            reopened.start(null, emptySet())
        }
    }

    @Test
    fun attemptsAreIsolatedByFileAndProfile() {
        val upload = LocalUploadRecovery(preferences, "account:first", file)
        val attempt = upload.start(null, emptySet())
        upload.finish(attempt, LocalUploadRecovery.Status.SENT)

        assertEquals(LocalUploadRecovery.Status.SENT, upload.read()?.status)
        assertNull(LocalUploadRecovery(preferences, "account:second", file).read())
        assertNull(LocalUploadRecovery(preferences, "other:first", file).read())
        assertNull(LocalUploadRecovery(preferences, "account:first", "content://media/audio/43").read())
    }

    @Test
    fun olderCompletionDoesNotReplaceNewAttempt() {
        val upload = LocalUploadRecovery(preferences, "account:profile", file)
        val first = upload.start(null, emptySet())
        upload.finish(first, LocalUploadRecovery.Status.CONFLICT)
        val retry = upload.start(upload.read(), setOf("unrelated-upload"))

        upload.finish(first, LocalUploadRecovery.Status.SENT)

        assertEquals(retry, upload.read())
    }

    private fun fakePreferences(): SharedPreferences {
        val stored = mutableMapOf<String, Any?>()
        return Proxy.newProxyInstance(javaClass.classLoader, arrayOf(SharedPreferences::class.java)) { _, method, args ->
            when (method.name) {
                "getString", "getStringSet" -> stored[args[0]] ?: args[1]
                "edit" -> {
                    val pending = mutableMapOf<String, Any?>()
                    Proxy.newProxyInstance(javaClass.classLoader, arrayOf(SharedPreferences.Editor::class.java)) { editor, call, values ->
                        when (call.name) {
                            "putString", "putStringSet" -> {
                                pending[values[0] as String] = values[1]
                                editor
                            }
                            "commit" -> {
                                stored.putAll(pending)
                                true
                            }
                            "apply" -> {
                                stored.putAll(pending)
                                null
                            }
                            else -> error("Unexpected editor call: ${call.name}")
                        }
                    }
                }
                else -> error("Unexpected preferences call: ${method.name}")
            }
        } as SharedPreferences
    }
}
