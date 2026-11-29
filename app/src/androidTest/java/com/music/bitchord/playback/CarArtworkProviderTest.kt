package com.music.bitchord.playback

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException

/** The head unit's path to a cover: a content:// key in, a square image out through a pipe. */
@RunWith(AndroidJUnit4::class)
class CarArtworkProviderTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private fun uriFor(key: String) = Uri.parse("content://${context.packageName}.carart/$key")

    @Test
    fun aRegisteredCoverReadsBackAsASquare() {
        val file = File(context.cacheDir, "carart-test-cover.png")
        Bitmap.createBitmap(800, 450, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.RED) }
            .let { bitmap -> file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) } }
        val key = CarArtwork.register(Uri.fromFile(file).toString())!!

        val decoded = context.contentResolver.openInputStream(uriFor(key))!!.use(BitmapFactory::decodeStream)

        assertNotNull("the pipe gave nothing decodable", decoded)
        assertEquals("a cover reaches the car square", decoded.width, decoded.height)
        file.delete()
    }

    @Test
    fun aKeyThisProcessNeverHandedOutIsRefused() {
        val refused = runCatching { context.contentResolver.openInputStream(uriFor("not-a-key"))!!.use { it.read() } }
        assertTrue("got ${refused.exceptionOrNull()}", refused.exceptionOrNull() is FileNotFoundException)
    }

    @Test
    fun aCoverThatCannotBeLoadedFailsTheRead() {
        val key = CarArtwork.register("file:///nonexistent/carart-missing.png")!!
        val failed = runCatching { context.contentResolver.openInputStream(uriFor(key))!!.use { it.readBytes() } }
        assertTrue("expected an error reading a missing cover, got ${failed.getOrNull()?.size} bytes", failed.exceptionOrNull() is IOException)
    }
}
