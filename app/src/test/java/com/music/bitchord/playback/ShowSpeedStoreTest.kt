package com.music.bitchord.playback

import android.content.SharedPreferences
import com.music.bitchord.playback.podcast.MAX_SHOWS
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

class ShowSpeedStoreTest {

    private lateinit var prefs: StringPrefs

    @Before
    fun setUp() {
        prefs = StringPrefs()
        ShowSpeedStore.initForTesting(prefs)
    }

    @Test
    fun `a show's speed survives a reload`() {
        ShowSpeedStore.set("financial audit", 1.5f, now = 1)
        ShowSpeedStore.initForTesting(prefs)

        assertEquals(1.5f, ShowSpeedStore.get("financial audit"))
        assertNull(ShowSpeedStore.get("another show"))
        assertNull(ShowSpeedStore.get(null))
    }

    @Test
    fun `the least recently set show goes first past the cap`() {
        for (i in 0..MAX_SHOWS) ShowSpeedStore.set("show$i", 1.2f, now = i.toLong())
        ShowSpeedStore.initForTesting(prefs)

        assertNull(ShowSpeedStore.get("show0"))
        assertEquals(1.2f, ShowSpeedStore.get("show1"))
        assertEquals(1.2f, ShowSpeedStore.get("show$MAX_SHOWS"))
    }

    @Test
    fun `an unreadable store starts empty`() {
        prefs.edit().putString("shows", "{not json").apply()
        ShowSpeedStore.initForTesting(prefs)

        assertNull(ShowSpeedStore.get("financial audit"))
        ShowSpeedStore.set("financial audit", 2.0f, now = 1)
        assertEquals(2.0f, ShowSpeedStore.get("financial audit"))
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
