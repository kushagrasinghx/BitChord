package com.music.bitchord.data.catalogs

import com.music.bitchord.data.sources.addon.AddonMeta
import java.nio.charset.StandardCharsets
import java.util.Base64

/** The Home card a catalog shelf showed, and where to open its page. */
data class CatalogEntry(
    val meta: AddonMeta,
    val baseUrl: String,
    val sourceName: String,
)

/**
 * A catalog page's identity, kept in the browse id itself.
 *
 * The page has to survive being reopened by id alone — the player's
 * "Playing from" does that after the view model that opened it is gone — so
 * the source URL and the catalog address travel inside the id rather than in
 * a side table. Opaque to every other layer: browse ids are keys, not URLs.
 */
const val CATALOG_PAGE_PREFIX = "addon-catalog:"

data class CatalogPageRef(
    val baseUrl: String,
    val type: String,
    val id: String,
    val sourceName: String,
)

fun catalogPageId(ref: CatalogPageRef): String {
    val raw = listOf(ref.baseUrl, ref.type, ref.id, ref.sourceName)
        .joinToString("\u0000")
        .toByteArray(StandardCharsets.UTF_8)
    val encoded = Base64.getUrlEncoder().withoutPadding().encodeToString(raw)
    return CATALOG_PAGE_PREFIX + encoded
}

fun parseCatalogPageId(browseId: String): CatalogPageRef? {
    if (!browseId.startsWith(CATALOG_PAGE_PREFIX)) return null
    return runCatching {
        val raw = Base64.getUrlDecoder()
            .decode(browseId.removePrefix(CATALOG_PAGE_PREFIX))
            .toString(StandardCharsets.UTF_8)
        val parts = raw.split('\u0000')
        require(parts.size == 4)
        CatalogPageRef(parts[0], parts[1], parts[2], parts[3])
    }.getOrNull()
}
