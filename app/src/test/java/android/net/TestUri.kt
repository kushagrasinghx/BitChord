package android.net

import android.os.Parcel

/**
 * A concrete [Uri] for JVM unit tests.
 *
 * The mockable android.jar has no usable Uri implementation (every method of
 * the stub returns a default), and Media3's DataSpec requires a non-null Uri.
 * This carries a raw string and just enough parsing for the playback data
 * source: scheme, authority, path and query. Test-only; nothing in the app
 * ever sees it.
 */
class TestUri(private val raw: String) : Uri() {

    private val scheme: String? = raw.substringBefore(':', "").takeIf { it.isNotEmpty() && ':' in raw }
    private val afterScheme: String = if (scheme != null) raw.substringAfter(':') else raw
    private val authority: String? = afterScheme
        .takeIf { it.startsWith("//") }
        ?.substring(2)
        ?.substringBefore('/')
        ?.substringBefore('?')
        ?.substringBefore('#')
        ?.takeIf { it.isNotEmpty() }
    private val path: String = afterScheme
        .let { if (it.startsWith("//")) it.substringAfter('/', "") else it }
        .substringBefore('?')
        .substringBefore('#')
        .let { if (authority != null) "/$it" else it }
        .substringBefore('?')
        .substringBefore('#')
    private val query: String? = raw.substringAfter('?', "").substringBefore('#').takeIf { '?' in raw }
    private val fragment: String? = raw.substringAfter('#', "").takeIf { '#' in raw }

    override fun buildUpon(): Uri.Builder = throw UnsupportedOperationException("test Uri")

    override fun getAuthority(): String? = authority

    override fun getEncodedAuthority(): String? = authority

    override fun getEncodedFragment(): String? = fragment

    override fun getEncodedPath(): String? = path

    override fun getEncodedQuery(): String? = query

    override fun getEncodedSchemeSpecificPart(): String? = afterScheme

    override fun getEncodedUserInfo(): String? = null

    override fun getFragment(): String? = fragment

    override fun getHost(): String? = authority?.substringAfter('@')?.substringBefore(':')

    override fun getLastPathSegment(): String? = path.substringAfterLast('/').takeIf { it.isNotEmpty() }

    override fun getPath(): String? = path

    override fun getPathSegments(): List<String> = path.split('/').filter { it.isNotEmpty() }

    override fun getPort(): Int = authority?.substringAfter(':', "")?.toIntOrNull() ?: -1

    override fun getQuery(): String? = query

    override fun getScheme(): String? = scheme

    override fun getSchemeSpecificPart(): String? = afterScheme

    override fun getUserInfo(): String? = null

    override fun isHierarchical(): Boolean = authority != null

    override fun isRelative(): Boolean = scheme == null

    override fun toString(): String = raw

    override fun equals(other: Any?): Boolean = other is Uri && other.toString() == raw

    override fun hashCode(): Int = raw.hashCode()

    override fun describeContents(): Int = 0

    override fun writeToParcel(dest: Parcel, flags: Int) = Unit
}
