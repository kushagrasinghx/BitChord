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
    private val wired = Regex("""appTls\(\)|preconfigured\s*=\s*(com\.music\.bitchord\.data\.)?Http\.""")

    @Test
    fun everyHttpClientGetsTheAppTls() {
        val roots = listOf("src/main/java", "../shared/src", "../sharedUi/src", "../tv/src/main/java").map(::File)
        val unwired = roots.filter(File::isDirectory)
            .flatMap { it.walk().filter { f -> f.extension == "kt" && "Test" !in f.path }.toList() }
            .mapNotNull { file ->
                val text = file.readText()
                val built = construction.findAll(text).count()
                val covered = wired.findAll(text).count()
                if (built > covered) "${file.path}: $built client(s), $covered wired" else null
            }
        assertTrue("clients built without appTls():\n" + unwired.joinToString("\n"), unwired.isEmpty())
    }
}
