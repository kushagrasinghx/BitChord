package com.music.azmusic.data.chords

/** Small, thread-safe process cache; never persisted and never populated with failures. */
internal class ChordMemoryCache<K, V>(
    private val capacity: Int,
    private val lifetimeMs: Long,
    private val nowMs: () -> Long = { System.nanoTime() / 1_000_000 },
) {
    private data class Entry<V>(val value: V, val createdAt: Long)
    private val values = LinkedHashMap<K, Entry<V>>(16, 0.75f, true)

    init { require(capacity > 0 && lifetimeMs > 0) }

    @Synchronized
    operator fun get(key: K): V? {
        val entry = values[key] ?: return null
        if (nowMs() - entry.createdAt >= lifetimeMs) {
            values.remove(key)
            return null
        }
        return entry.value
    }

    @Synchronized
    fun put(key: K, value: V) {
        values[key] = Entry(value, nowMs())
        while (values.size > capacity) values.remove(values.keys.first())
    }
}
