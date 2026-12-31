/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.portalinstaller.data.companion

import android.graphics.BitmapFactory
import android.graphics.Color
import android.media.ExifInterface
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Android's real decoder on a generated picture: red left, blue right, stored lying down, with a made-up place and date. */
@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 28)
class HeicConversionDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val folder = File(instrumentation.targetContext.cacheDir, "heic-test").apply { mkdirs() }
    private val jpeg = File(folder, "out.jpg")
    private val picture = instrumentation.context.assets.open("qa-photo-lying.heic").use { it.readBytes() }

    @After fun cleanUp() { folder.deleteRecursively() }

    @Test fun theJpegStandsUprightKeepsItsDayAndHasNoPlace() {
        assertTrue(PhotoFormat.isHeic(picture))
        HeicPhotos.toJpeg(picture.inputStream(), folder, jpeg, AndroidHeicConverter)

        val bitmap = requireNotNull(BitmapFactory.decodeFile(jpeg.path))
        try {
            assertEquals(480, bitmap.width)
            assertEquals(640, bitmap.height)
            val top = bitmap.getPixel(240, 100)
            val bottom = bitmap.getPixel(240, 540)
            assertTrue("red on top", Color.red(top) > 150 && Color.blue(top) < 100)
            assertTrue("blue below", Color.blue(bottom) > 150 && Color.red(bottom) < 100)
        } finally { bitmap.recycle() }

        val exif = ExifInterface(jpeg.path)
        assertEquals("2020:02:03 04:05:06", exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL))
        assertFalse(exif.getLatLong(FloatArray(2)))
        assertNull(exif.getAttribute(ExifInterface.TAG_GPS_LATITUDE))
        // Not turned a second time by whoever shows it.
        assertTrue(exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, 1) in 0..1)
        assertEquals("only the JPEG is left", listOf("out.jpg"), folder.list()!!.toList())
    }

    /** The same picture stored in every way a phone can: red and green on top, blue and white below. */
    private fun cornersOf(turn: Int): List<String> {
        val stored = instrumentation.context.assets.open("qa-turn-$turn.heic").use { it.readBytes() }
        HeicPhotos.toJpeg(stored.inputStream(), folder, jpeg, AndroidHeicConverter)
        val bitmap = requireNotNull(BitmapFactory.decodeFile(jpeg.path))
        try {
            assertEquals("$turn: size", 480 to 640, bitmap.width to bitmap.height)
            fun colour(x: Int, y: Int): String = bitmap.getPixel(x, y).let {
                listOf("r" to Color.red(it), "g" to Color.green(it), "b" to Color.blue(it)).filter { (_, v) -> v > 150 }.joinToString("") { (c, _) -> c }
            }
            return listOf(colour(120, 160), colour(360, 160), colour(120, 480), colour(360, 480))
        } finally { bitmap.recycle() }
    }

    /** All of them are looked at before it fails: which ones are wrong tells what this Android version leaves undone. */
    private fun assertUpright(vararg turns: Int) =
        assertEquals(turns.associateWith { listOf("r", "g", "b", "rgb") }, turns.associateWith { cornersOf(it) })

    @Test fun everyRotationArrivesUpright() = assertUpright(1, 3, 6, 8)

    @Test fun mirroredPhotosArriveTheRightWayRound() = assertUpright(2, 4, 5, 7)

    @Test fun aCutOffPhotoIsRefusedInWords() {
        val error = runCatching {
            // The description is whole (it ends at byte 562), the picture itself is missing.
            HeicPhotos.toJpeg(picture.copyOf(580).inputStream(), folder, jpeg, AndroidHeicConverter)
        }.exceptionOrNull()
        assertEquals(HeicPhotos.UNREADABLE, error?.message)
        assertEquals(emptyList<String>(), folder.list()!!.toList())
    }
}
