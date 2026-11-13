package com.music.bitchord.ui.appearance

import com.music.bitchord.ui.graphics.decodeFileToImageBitmap
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class HemuBackgroundSystemTest {

    private val testImageFile: File by lazy {
        val candidate1 = File("Logo.png")
        if (candidate1.exists()) candidate1.absoluteFile
        else File("../Logo.png").absoluteFile
    }

    @Before
    fun setUp() {
        HemuBackgroundState.resetAll()
    }

    @After
    fun tearDown() {
        HemuBackgroundState.resetAll()
    }

    @Test
    fun testRealImageDecoding() {
        println("testImageFile absolute path: ${testImageFile.absolutePath}, exists: ${testImageFile.exists()}, length: ${testImageFile.length()}")
        assertTrue(testImageFile.exists(), "Image should exist: ${testImageFile.absolutePath}")
        try {
            val bitmap = decodeFileToImageBitmap(testImageFile)
            if (bitmap == null) {
                // Try direct loadImageBitmap with stacktrace
                testImageFile.inputStream().buffered().use { stream ->
                    androidx.compose.ui.res.loadImageBitmap(stream)
                }
            }
            assertNotNull(bitmap, "decodeFileToImageBitmap must succeed for valid image")
            assertTrue(bitmap.width > 0, "Image width must be > 0: ${bitmap.width}")
            assertTrue(bitmap.height > 0, "Image height must be > 0: ${bitmap.height}")
        } catch (t: Throwable) {
            t.printStackTrace()
            throw t
        }
    }

    @Test
    fun testGlobalWallpaperAndInheritance() {
        assertTrue(testImageFile.exists())
        HemuBackgroundState.setScreenImage(BackgroundScreen.GLOBAL, testImageFile.absolutePath)

        val globalResolved = HemuBackgroundState.resolve(BackgroundScreen.GLOBAL)
        assertNotNull(globalResolved)
        assertEquals(testImageFile.absolutePath, globalResolved.imageFile.absolutePath)
        assertEquals(false, globalResolved.isInherited)

        // HOME should inherit from GLOBAL
        val homeResolved = HemuBackgroundState.resolve(BackgroundScreen.HOME)
        assertNotNull(homeResolved)
        assertEquals(testImageFile.absolutePath, homeResolved.imageFile.absolutePath)
        assertEquals(true, homeResolved.isInherited)
        assertEquals(BackgroundScreen.GLOBAL, homeResolved.sourceScreen)

        // LIBRARY should inherit from GLOBAL
        val libraryResolved = HemuBackgroundState.resolve(BackgroundScreen.LIBRARY)
        assertNotNull(libraryResolved)
        assertEquals(testImageFile.absolutePath, libraryResolved.imageFile.absolutePath)
        assertEquals(true, libraryResolved.isInherited)
    }

    @Test
    fun testScreenOverrideAndReset() {
        HemuBackgroundState.setScreenImage(BackgroundScreen.GLOBAL, testImageFile.absolutePath)
        
        // Override NOW_PLAYING
        HemuBackgroundState.setScreenImage(BackgroundScreen.NOW_PLAYING, testImageFile.absolutePath)
        HemuBackgroundState.updateConfig(BackgroundScreen.NOW_PLAYING) {
            it.copy(opacity = 0.5f, blurRadiusDp = 10f, fitMode = BackgroundFitMode.FIT)
        }

        val npResolved = HemuBackgroundState.resolve(BackgroundScreen.NOW_PLAYING)
        assertNotNull(npResolved)
        assertEquals(false, npResolved.isInherited)
        assertEquals(0.5f, npResolved.opacity, 0.001f)
        assertEquals(10f, npResolved.blurRadiusDp, 0.001f)
        assertEquals(BackgroundFitMode.FIT, npResolved.fitMode)

        // Reset NOW_PLAYING override
        HemuBackgroundState.resetScreen(BackgroundScreen.NOW_PLAYING)
        val npAfterReset = HemuBackgroundState.resolve(BackgroundScreen.NOW_PLAYING)
        assertNotNull(npAfterReset)
        assertEquals(true, npAfterReset.isInherited)
        assertEquals(BackgroundScreen.GLOBAL, npAfterReset.sourceScreen)
    }

    @Test
    fun testSerializationAndInitialization() {
        var persistedJson: String? = null
        HemuBackgroundState.initialize(null) { json ->
            persistedJson = json
        }

        HemuBackgroundState.setScreenImage(BackgroundScreen.GLOBAL, testImageFile.absolutePath)
        assertNotNull(persistedJson)
        println("persistedJson: $persistedJson")
        assertTrue(persistedJson.contains("global"))

        val savedJson = requireNotNull(persistedJson) { "persistedJson must not be null" }
        // Re-initialize from persistedJson
        HemuBackgroundState.resetAll()
        assertNull(HemuBackgroundState.resolve(BackgroundScreen.GLOBAL))

        try {
            val json = kotlinx.serialization.json.Json { ignoreUnknownKeys = true; encodeDefaults = true }
            val map = json.decodeFromString<Map<String, BackgroundConfig>>(savedJson)
            println("decoded map: $map")
            HemuBackgroundState.initialize(savedJson) {}
            val reloaded = HemuBackgroundState.resolve(BackgroundScreen.GLOBAL)
            println("reloaded resolved: $reloaded")
            assertNotNull(reloaded)
            assertEquals(testImageFile.absolutePath, reloaded.imageFile.absolutePath)
        } catch (t: Throwable) {
            t.printStackTrace()
            throw t
        }
    }
}
