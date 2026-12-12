package com.music.bitchord.playback

/**
 * The last few values, each kept for [ttlMs]. For the car's playlist pages: going back and
 * opening the same playlist again shouldn't refetch it, while an edit on the phone still
 * shows within [ttlMs].
 */
internal class ShortLivedCache<K, V>(
    private val ttlMs: Long,
    private val maxEntries: Int,
    private val now: () -> Long,
) {
    private class Entry<V>(val value: V, val at: Long)

    // Access order, so the least recently used goes first when over [maxEntries].
    private val entries = object : LinkedHashMap<K, Entry<V>>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<K, Entry<V>>) = size > maxEntries
    }

    @Synchronized
    fun get(key: K): V? {
        val entry = entries[key] ?: return null
        if (now() - entry.at >= ttlMs) {
            entries.remove(key)
            return null
        }
        return entry.value
    }

    @Synchronized
    fun put(key: K, value: V) {
        entries[key] = Entry(value, now())
    }
}
