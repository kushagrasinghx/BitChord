package com.music.bitchord.playback

import android.content.SharedPreferences
import com.music.bitchord.data.model.PlaybackSourceType
import com.music.bitchord.data.model.QueueTier
import com.music.bitchord.data.model.Song
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

/**
 * Progress must keep being saved after a bounded queue is restored (issue #2006).
 *
 * `restoreBoundedQueue` rebuilds the physical rows from `restoreProjection`.
 * `BoundedContextPersistence.savePlaybackState` only accepts progress for the
 * entry id stored beside the snapshot, so a restored row must keep the id the
 * snapshot persisted for it: a fresh `window:<uuid>` id there makes every later
 * position update a no-op and the next cold start resumes at the stale
 * position.
 */
class BoundedContextRestoreThenSaveTest {

    private lateinit var prefs: FakeSharedPreferences

    @Before
    fun setUp() {
        prefs = FakeSharedPreferences()
        BoundedContextPersistence.initForTesting(prefs)
    }

    private val source = QueueSource("Release", PlaybackSourceType.BROWSE, "release-1")

    private fun song(id: String) = Song(
        videoId = id,
        title = "Title $id",
        artist = "Artist",
        thumbnailUrl = "https://img/$id",
        durationText = "3:21",
    )

    @Test
    fun `restored rows keep the persisted entry ids so progress keeps saving`() {
        val canonical = List(40) { song("track-$it") }
        val window = QueueWindow(40, shuffleSeed = 11L).startAt(25, shuffle = false)
        val entries = canonical.indices.map { index ->
            BoundedContextPersistence.Entry(
                song = canonical[index].copy(
                    queueTier = QueueTier.CONTEXT,
                    queueEntryId = "window:$index",
                ),
                canonicalIndex = index,
                cycleId = window.cycleId,
            )
        }
        BoundedContextPersistence.saveImmediately(
            BoundedContextPersistence.State(
                context = ContextSnapshot(
                    contextToken = "context-token",
                    sourceKey = "${source.type.name}:${source.id.orEmpty()}",
                    browseId = source.id,
                    songs = canonical.map { it.copy(queueTier = QueueTier.CONTEXT) },
                    version = 8L,
                    continuationToken = null,
                    continuationState = ContinuationState.EXHAUSTED,
                ),
                source = source,
                window = window.snapshot(),
                entries = entries,
                currentIndex = 25,
                positionMs = 18_150L,
            ),
        )

        val persisted = requireNotNull(BoundedContextPersistence.load())
        val projected = requireNotNull(BoundedContextPersistence.restoreProjection(persisted))
        val restoredWindow = requireNotNull(QueueWindow.restore(projected.window))
        val items = restoredBoundedItems(projected.entries, restoredWindow)
        val current = items[projected.currentIndex]

        assertEquals("window:25", current.queueEntryId)

        BoundedContextPersistence.savePlaybackState(current.queueEntryId, 22_310L)
        assertEquals(22_310L, BoundedContextPersistence.load()!!.positionMs)
    }

    private class FakeSharedPreferences : SharedPreferences {
        private val values = HashMap<String, Any?>()

        override fun getAll(): MutableMap<String, *> = HashMap(values)
        override fun getString(key: String?, defValue: String?): String? = values[key] as? String ?: defValue
        @Suppress("UNCHECKED_CAST")
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? =
            values[key] as? MutableSet<String> ?: defValues
        override fun getInt(key: String?, defValue: Int): Int = values[key] as? Int ?: defValue
        override fun getLong(key: String?, defValue: Long): Long = values[key] as? Long ?: defValue
        override fun getFloat(key: String?, defValue: Float): Float = values[key] as? Float ?: defValue
        override fun getBoolean(key: String?, defValue: Boolean): Boolean = values[key] as? Boolean ?: defValue
        override fun contains(key: String?): Boolean = values.containsKey(key)
        override fun edit(): SharedPreferences.Editor = Editor(this)
        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}

        private class Editor(private val prefs: FakeSharedPreferences) : SharedPreferences.Editor {
            private val pending = HashMap<String, Any?>()
            private val removed = HashSet<String>()
            private var clearAll = false

            override fun putString(key: String?, value: String?) = apply { if (key != null) pending[key] = value }
            override fun putStringSet(key: String?, values: MutableSet<String>?) = apply { if (key != null) pending[key] = values }
            override fun putInt(key: String?, value: Int) = apply { if (key != null) pending[key] = value }
            override fun putLong(key: String?, value: Long) = apply { if (key != null) pending[key] = value }
            override fun putFloat(key: String?, value: Float) = apply { if (key != null) pending[key] = value }
            override fun putBoolean(key: String?, value: Boolean) = apply { if (key != null) pending[key] = value }
            override fun remove(key: String?) = apply { if (key != null) removed += key }
            override fun clear() = apply { clearAll = true }
            override fun commit(): Boolean { apply(); return true }
            override fun apply() {
                if (clearAll) prefs.values.clear()
                removed.forEach { prefs.values.remove(it) }
                prefs.values.putAll(pending)
            }
        }
    }
}
