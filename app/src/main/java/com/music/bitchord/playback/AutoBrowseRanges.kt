package com.music.bitchord.playback

// Media3's legacy browser truncates a response at 256 KiB. Reserve space for its envelope.
private const val AUTO_BROWSE_BYTES = 240 * 1024

internal fun <T> autoBrowseRangeItems(
    range: IntRange,
    itemAt: (Int) -> T,
    bytesOf: (T) -> Long,
    folder: (IntRange) -> T,
): List<T> {
    val items = mutableListOf<T>()
    var bytes = 0L
    for (index in range) {
        val item = itemAt(index)
        bytes += bytesOf(item)
        if (bytes >= AUTO_BROWSE_BYTES && range.first < range.last) {
            val middle = range.first + (range.last - range.first) / 2
            return listOf(folder(range.first..middle), folder(middle + 1..range.last))
        }
        items += item
    }
    return items
}
