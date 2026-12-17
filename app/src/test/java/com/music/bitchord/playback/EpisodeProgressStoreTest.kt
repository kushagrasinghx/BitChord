package com.music.bitchord.playback

import android.content.SharedPreferences
import com.music.bitchord.playback.podcast.MAX_EPISODES
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class EpisodeProgressStoreTest {

    private lateinit var prefs: StringPrefs

    @Before
    fun setUp() {
        prefs = StringPrefs()
        EpisodeProgressStore.initForTesting(prefs)
    }

    @Test
    fun `progress survives a reload`() {
        EpisodeProgressStore.record("ep1", positionMs = 60_000, durationMs = 3_600_000, now = 5)
        EpisodeProgressStore.initForTesting(prefs)

        val p = EpisodeProgressStore.get("ep1")!!
        assertEquals(60_000L, p.positionMs)
        assertEquals(3_600_000L, p.durationMs)
        assertEquals(5L, p.updatedAt)
    }

    @Test
    fun `recording near the end marks it played`() {
        EpisodeProgressStore.record("ep1", positionMs = 3_590_000, durationMs = 3_600_000, now = 1)

        assertTrue(EpisodeProgressStore.get("ep1")!!.played)
    }

    @Test
    fun `the least recently touched episode goes first past the cap`() {
        for (i in 0..MAX_EPISODES) {
            EpisodeProgressStore.record("ep$i", positionMs = 60_000, durationMs = 3_600_000, now = i.toLong())
        }
        EpisodeProgressStore.initForTesting(prefs)

        assertNull(EpisodeProgressStore.get("ep0"))
        assertEquals(60_000L, EpisodeProgressStore.get("ep1")?.positionMs)
        assertEquals(60_000L, EpisodeProgressStore.get("ep$MAX_EPISODES")?.positionMs)
    }

    @Test
    fun `the snapshot is saved and survives a reload, and an entry from before it still loads`() {
        prefs.edit().putString("episodes", """{"old":{"positionMs":60000,"durationMs":3600000,"played":false,"updatedAt":1}}""").apply()
        EpisodeProgressStore.initForTesting(prefs)
        assertNull(EpisodeProgressStore.get("old")!!.title)

        EpisodeProgressStore.record("ep1", 60_000, 3_600_000, now = 2, title = "Ep", show = "Show", artworkUrl = "art")
        EpisodeProgressStore.record("ep1", 70_000, 3_600_000, now = 3)
        EpisodeProgressStore.initForTesting(prefs)

        val p = EpisodeProgressStore.get("ep1")!!
        assertEquals(Triple("Ep", "Show", "art"), Triple(p.title, p.show, p.artworkUrl))
        assertEquals(70_000L, p.positionMs)
    }

    @Test
    fun `an unreadable store starts empty`() {
        prefs.edit().putString("episodes", "{not json").apply()
        EpisodeProgressStore.initForTesting(prefs)

        assertNull(EpisodeProgressStore.get("ep1"))
        EpisodeProgressStore.record("ep1", positionMs = 60_000, durationMs = 3_600_000, now = 1)
        assertEquals(60_000L, EpisodeProgressStore.get("ep1")?.positionMs)
    }

    @Test
    fun `marking played and clearing survive a reload and are published`() {
        EpisodeProgressStore.record("ep1", positionMs = 60_000, durationMs = 3_600_000, now = 1)
        assertEquals(60_000L, EpisodeProgressStore.changes.value["ep1"]?.positionMs)

        EpisodeProgressStore.markPlayed("ep1", now = 2)
        assertTrue(EpisodeProgressStore.changes.value["ep1"]!!.played)
        EpisodeProgressStore.initForTesting(prefs)
        assertTrue(EpisodeProgressStore.get("ep1")!!.played)
        assertEquals(60_000L, EpisodeProgressStore.get("ep1")!!.positionMs)

        EpisodeProgressStore.clear("ep1")
        assertNull(EpisodeProgressStore.changes.value["ep1"])
        EpisodeProgressStore.initForTesting(prefs)
        assertNull(EpisodeProgressStore.get("ep1"))
    }

    /** Only strings: the store keeps everything in one JSON value. */
    private class StringPrefs : SharedPreferences {
        val data = mutableMapOf<String, String>()
        override fun getString(key: String?, defValue: String?) = data[key] ?: defValue
        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            override fun putString(key: String?, value: String?) = apply { if (key != null && value != null) data[key] = value }
            override fun commit() = true
            override fun apply() {}
            override fun putStringSet(key: String?, values: MutableSet<String>?) = TODO()
            override fun putInt(key: String?, value: Int) = TODO()
            override fun putLong(key: String?, value: Long) = TODO()
            override fun putFloat(key: String?, value: Float) = TODO()
            override fun putBoolean(key: String?, value: Boolean) = TODO()
            override fun remove(key: String?) = TODO()
            override fun clear() = TODO()
        }
        override fun getAll() = data
        override fun getStringSet(key: String?, defValues: MutableSet<String>?) = TODO()
        override fun getInt(key: String?, defValue: Int) = TODO()
        override fun getLong(key: String?, defValue: Long) = TODO()
        override fun getFloat(key: String?, defValue: Float) = TODO()
        override fun getBoolean(key: String?, defValue: Boolean) = TODO()
        override fun contains(key: String?) = data.containsKey(key)
        override fun registerOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) {}
        override fun unregisterOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) {}
    }
}
