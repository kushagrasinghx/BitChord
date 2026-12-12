package com.music.bitchord

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.music.bitchord.data.CollectionCoverKey
import com.music.bitchord.data.PlaylistCoverStore
import java.io.File
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CollectionCoverImportTest {
    @Test
    fun importsCenterCroppedWebpAndKeepsItIfReplacementCannotDecode() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val key = CollectionCoverKey.album("cover-test-${UUID.randomUUID()}")
        val source = File.createTempFile("cover-test-", ".png", context.cacheDir)
        try {
            val bitmap = Bitmap.createBitmap(900, 300, Bitmap.Config.ARGB_8888)
            try {
                bitmap.eraseColor(Color.RED)
                for (x in 300 until 600) for (y in 0 until 300) bitmap.setPixel(x, y, Color.BLUE)
                source.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            } finally {
                bitmap.recycle()
            }
            val uri = Uri.fromFile(source)
            PlaylistCoverStore.set(context, key, uri)
            val initial = PlaylistCoverStore.covers.value.getValue(key)
            assertEquals("WEBP", initial.file.readBytes().decodeToString(8, 12))
            val imported = requireNotNull(BitmapFactory.decodeFile(initial.file.path))
            try {
                assertEquals(512, imported.width)
                assertEquals(512, imported.height)
                for (x in listOf(10, 256, 501)) {
                    val pixel = imported.getPixel(x, 256)
                    assertTrue(Color.blue(pixel) > 200 && Color.red(pixel) < 50)
                }
            } finally {
                imported.recycle()
            }

            source.writeText("not an image")
            assertTrue(runCatching { PlaylistCoverStore.set(context, key, uri) }.isFailure)
            assertEquals(initial, PlaylistCoverStore.covers.value[key])
            assertTrue(initial.file.isFile)

            val replacement = Bitmap.createBitmap(300, 900, Bitmap.Config.ARGB_8888)
            try {
                replacement.eraseColor(Color.GREEN)
                source.outputStream().use { assertTrue(replacement.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            } finally {
                replacement.recycle()
            }
            PlaylistCoverStore.set(context, key, uri)
            val updated = PlaylistCoverStore.covers.value.getValue(key)
            assertNotEquals(initial.file, updated.file)
            assertFalse(initial.file.exists())
            PlaylistCoverStore.markUnreadable(key, initial)
            assertEquals(updated, PlaylistCoverStore.covers.value[key])
            PlaylistCoverStore.remove(context, key)
            assertNull(PlaylistCoverStore.covers.value[key])
            assertFalse(updated.file.exists())
        } finally {
            PlaylistCoverStore.remove(context, key)
            source.delete()
        }
        Unit
    }
}
