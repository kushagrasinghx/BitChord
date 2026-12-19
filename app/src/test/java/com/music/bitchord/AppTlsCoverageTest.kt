package com.music.bitchord

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Every HTTP client the app builds must get the post-quantum TLS from [com.music.bitchord.data.appTls]
 * or reuse Http's clients. A client built any other way silently stays on classical TLS,
 * and the device test can't see it, so this checks the sources instead.
 */
class AppTlsCoverageTest {

    private val construction = Regex("""OkHttpClient\.Builder\(\)|HttpClient\((OkHttp)?\)|HttpClient\s*(\(OkHttp\))?\s*\{""")
    // A call, not appTls's own definition (`fun OkHttpClient.Builder.appTls()`).
    private val wired = Regex("""(?<!Builder)\.appTls\(\)|\bconfig\s*\{\s*appTls\(\)|preconfigured\s*=\s*(com\.music\.bitchord\.data\.)?Http\.""")
    private val comment = Regex("""^\s*(//|/?\*).*$""", RegexOption.MULTILINE)

    @Test
    fun everyHttpClientGetsTheAppTls() {
        val roots = listOf("src/main/java", "../shared/src", "../sharedUi/src", "../tv/src/main/java").map(::File)
        roots.forEach { assertTrue("not a directory, so nothing was checked: $it", it.isDirectory) }
        val unwired = roots
            // Test source sets (jvmTest, commonTest) are skipped; a main file with Test in its name is not.
            .flatMap { it.walk().onEnter { dir -> !dir.name.endsWith("Test") }.filter { f -> f.extension == "kt" }.toList() }
            .mapNotNull { file ->
                // Without comments: a doc comment that mentions appTls() must not cover a real client.
                val text = file.readText().replace(comment, "")
                val built = construction.findAll(text).count()
                val covered = wired.findAll(text).count()
                if (built > covered) "${file.path}: $built client(s), $covered wired" else null
            }
        assertTrue("clients built without appTls():\n" + unwired.joinToString("\n"), unwired.isEmpty())
    }
}
