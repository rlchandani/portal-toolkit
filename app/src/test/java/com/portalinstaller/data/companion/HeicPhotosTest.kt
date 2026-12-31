/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.portalinstaller.data.companion

import android.content.ContentResolver
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.provider.OpenableColumns
import com.portalinstaller.share.ShareItem
import com.portalinstaller.share.ShareJobStore
import com.portalinstaller.share.ShareStaging
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito
import org.mockito.stubbing.Answer

/** HEIC becomes a JPEG on the phone; everything else leaves it exactly as it came. The decoding itself: HeicConversionDeviceTest. */
class HeicPhotosTest {
    private val cache: File = Files.createTempDirectory("heic-cache").toFile()
    private val jobs: File = Files.createTempDirectory("heic-jobs").toFile()
    private val store = ShareJobStore(jobs)

    private val jpegBytes = byteArrayOf(-1, -40, -1, -31) + ByteArray(5_000) { (it % 251).toByte() }
    private val converted = byteArrayOf(-1, -40, -1, -32) + ByteArray(900) { 7 }
    private val heicBytes = ftyp("heic", "mif1", "heic") + ByteArray(4_000) { 3 }
    private val mark = MessageDigest.getInstance("SHA-256").digest(heicBytes).take(16).joinToString("") { "%02x".format(it) }
    private val writesJpeg = HeicConverter { _, jpeg -> jpeg.writeBytes(converted) }
    private val mustNotRun = HeicConverter { _, _ -> throw AssertionError("only HEIC is converted") }

    @After fun cleanUp() {
        cache.deleteRecursively()
        jobs.deleteRecursively()
    }

    private fun ftyp(major: String, vararg compatible: String): ByteArray {
        val brands = compatible.joinToString("").toByteArray(Charsets.US_ASCII)
        val size = 16 + brands.size
        return byteArrayOf(0, 0, 0, size.toByte()) + "ftyp$major".toByteArray(Charsets.US_ASCII) + ByteArray(4) + brands
    }

    /** What Android answers for one picked or shared file. */
    private fun phoneWith(bytes: ByteArray, name: String?, mime: String?, size: Long? = bytes.size.toLong()): Context {
        val details = cursor(name, size)
        val resolver = Mockito.mock(ContentResolver::class.java, Answer<Any?> { call ->
            when (call.method.name) {
                "query" -> details
                "getType" -> mime
                "openInputStream" -> ByteArrayInputStream(bytes)
                else -> null
            }
        })
        val context = Mockito.mock(Context::class.java)
        Mockito.`when`(context.applicationContext).thenReturn(context)
        Mockito.`when`(context.contentResolver).thenReturn(resolver)
        Mockito.`when`(context.cacheDir).thenReturn(cache)
        return context
    }

    private fun cursor(name: String?, size: Long?): Cursor {
        val cursor = Mockito.mock(Cursor::class.java)
        Mockito.`when`(cursor.moveToFirst()).thenReturn(true)
        Mockito.`when`(cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)).thenReturn(0)
        Mockito.`when`(cursor.getColumnIndex(OpenableColumns.SIZE)).thenReturn(1)
        Mockito.`when`(cursor.getString(0)).thenReturn(name)
        Mockito.`when`(cursor.isNull(1)).thenReturn(size == null)
        Mockito.`when`(cursor.getLong(1)).thenReturn(size ?: 0L)
        return cursor
    }

    private fun picked(context: Context, converter: HeicConverter): CompanionUpload =
        CompanionPhotos.uriSources(context, listOf(Mockito.mock(Uri::class.java)), converter).single().prepare()

    private fun shared(context: Context, converter: HeicConverter): ShareItem =
        ShareStaging.stage(context, listOf(Mockito.mock(Uri::class.java)), store, "job", converter).items.single()

    private fun CompanionUpload.bytes() = open().use { it.readBytes() }
    private fun leftovers() = cache.listFiles().orEmpty().map { it.name }

    @Test fun heicIsRecognisedByItsContent() {
        for (brand in listOf("heic", "heix", "heim", "heis", "hevc", "hevx", "mif1", "msf1"))
            assertTrue(brand, PhotoFormat.isHeic(ftyp(brand, "miaf")))
        assertTrue(PhotoFormat.isHeic(ftyp("abcd", "mif1", "heic")))
        assertFalse("AVIF", PhotoFormat.isHeic(ftyp("avif", "mif1", "miaf")))
        assertFalse("video", PhotoFormat.isHeic(ftyp("isom", "mp41")))
        assertFalse(PhotoFormat.isHeic(jpegBytes))
        assertFalse(PhotoFormat.isHeic(ByteArray(0)))
        // A box that claims to be longer than the file, and one cut off in the middle of a brand.
        assertTrue(PhotoFormat.isHeic(byteArrayOf(127, -1, -1, -1) + "ftypheic".toByteArray()))
        assertFalse(PhotoFormat.isHeic(ftyp("abcd", "heic").copyOf(18)))
    }

    @Test fun theNameFollowsTheContent() {
        assertEquals("IMG_1.jpg", PhotoFormat.nameFor("IMG_1.HEIC", heicBytes))
        assertEquals("IMG_1.JPG", PhotoFormat.nameFor("IMG_1.JPG", heicBytes))
        assertEquals("Lake 24.07.jpg", PhotoFormat.nameFor("Lake 24.07", heicBytes))
        assertEquals("a.jpg", PhotoFormat.nameFor("a.png", heicBytes))
        // Some apps hand out a finished JPEG under the old name.
        assertEquals("IMG_1.jpg", PhotoFormat.nameFor("IMG_1.heic", jpegBytes))
        assertEquals("IMG_1.jpeg", PhotoFormat.nameFor("IMG_1.jpeg", jpegBytes))
        assertEquals("a.png", PhotoFormat.nameFor("a.png", jpegBytes))
    }

    @Test fun aFiftyMegapixelPhotoIsReadSmallerAndAnOrdinaryOneInFull() {
        assertEquals(1, HeicPhotos.sampleSize(4032, 3024))
        assertEquals(1, HeicPhotos.sampleSize(3468, 4624))
        assertEquals(2, HeicPhotos.sampleSize(8160, 6144))
        assertEquals(4, HeicPhotos.sampleSize(16320, 12240))
        for ((w, h) in listOf(8160 to 6144, 5712 to 4284, 16320 to 12240, 30000 to 3000)) {
            val sample = HeicPhotos.sampleSize(w, h)
            val pixels = (w / sample).toLong() * (h / sample)
            assertTrue("$w x $h", pixels <= HeicPhotos.MAX_PIXELS)
            // A Portal draws at most 3 megapixels.
            assertTrue("$w x $h", pixels >= 3L * 1024 * 1024)
        }
    }

    @Test fun aPickedHeicIsSentAsJpegAndLeavesNothingBehind() {
        val upload = picked(phoneWith(heicBytes, "IMG_1.HEIC", "image/heic"), writesJpeg)
        assertEquals("IMG_1-$mark.jpg", upload.name)
        assertTrue(upload.fixedName)
        assertEquals("image/jpeg", upload.contentType)
        assertEquals(converted.size.toLong(), upload.length)
        assertArrayEquals(converted, upload.bytes())
        assertEquals("only the JPEG waits", 1, leftovers().size)
        upload.dispose()
        assertEquals(emptyList<String>(), leftovers())
    }

    @Test fun aPickedHeicWithoutNameOrSizeStillArrives() {
        val upload = picked(phoneWith(heicBytes, null, null, size = null), writesJpeg)
        assertEquals("image-1-$mark.jpg", upload.name)
        assertArrayEquals(converted, upload.bytes())
    }

    @Test fun aHeicAboveTheUploadLimitIsMeasuredAfterItWasConverted() {
        val large = heicBytes + ByteArray(CompanionPhotos.MAX_IMAGE_BYTES.toInt())
        var read = 0L
        val upload = picked(phoneWith(large, "big.heic", "image/heic")) { heic, jpeg ->
            read = heic.length()
            jpeg.writeBytes(converted)
        }
        assertEquals(large.size.toLong(), read)
        assertEquals(converted.size.toLong(), upload.length)
    }

    @Test fun aPickedJpegKeepsEveryByte() {
        for (size in listOf(jpegBytes.size.toLong(), null)) {
            val upload = picked(phoneWith(jpegBytes, "IMG_2.jpg", "image/jpeg", size), mustNotRun)
            assertEquals("IMG_2.jpg", upload.name)
            assertFalse(upload.fixedName)
            assertEquals(jpegBytes.size.toLong(), upload.length)
            assertArrayEquals(jpegBytes, upload.bytes())
            upload.dispose()
        }
        assertEquals(emptyList<String>(), leftovers())
    }

    @Test fun theNameIsFixedForOnePhotoAndDiffersForAnother() {
        fun nameOf(bytes: ByteArray) = picked(phoneWith(bytes, "IMG_1.HEIC", "image/heic"), writesJpeg).also { it.dispose() }.name
        assertEquals(nameOf(heicBytes), nameOf(heicBytes))
        assertEquals(nameOf(heicBytes), shared(phoneWith(heicBytes, "IMG_1.HEIC", "image/heic"), writesJpeg).name)
        assertFalse(nameOf(heicBytes) == nameOf(heicBytes + 1.toByte()))
        assertEquals("128 bits", 32, mark.length)
        val longest = HeicPhotos.fixedName("\u5199".repeat(124) + ".jpg", mark)
        assertTrue(longest.length <= 128 && longest.toByteArray().size <= 255)
        assertTrue(longest.endsWith("-$mark.jpg"))
        assertEquals(longest, CompanionPhotos.safeName(longest))
        val emoji = "\uD83D\uDE00"
        assertEquals("x".repeat(59) + "-$mark.jpg", HeicPhotos.fixedName("x".repeat(59) + emoji + ".jpg", mark))
        assertEquals("x".repeat(58) + emoji + "-$mark.jpg", HeicPhotos.fixedName("x".repeat(58) + emoji + ".jpg", mark))
    }

    @Test fun anotherAndroidVersionWritesOtherBytesUnderTheSameName() {
        val phone = phoneWith(heicBytes, "IMG_1.HEIC", "image/heic")
        val before = picked(phone, writesJpeg)
        val after = picked(phone) { _, jpeg -> jpeg.writeBytes(converted + 1.toByte()) }
        assertEquals(before.name, after.name)
        assertFalse(before.length == after.length)
        before.dispose(); after.dispose()
    }

    @Test fun aSharedHeicIsStagedAsJpegUnderItsOwnName() {
        val item = shared(phoneWith(heicBytes, "IMG_1.HEIC", "image/heic"), writesJpeg)
        assertEquals("IMG_1-$mark.jpg", item.name)
        assertTrue(item.fixedName)
        assertEquals(converted.size.toLong(), item.bytes)
        assertArrayEquals(converted, store.itemFile("job", item.id).readBytes())
        assertEquals(emptyList<String>(), leftovers())
    }

    @Test fun aSharedJpegKeepsEveryByte() {
        val item = shared(phoneWith(jpegBytes, "IMG_2.jpg", "image/jpeg"), mustNotRun)
        assertEquals("IMG_2.jpg", item.name)
        assertFalse(item.fixedName)
        assertEquals(jpegBytes.size.toLong(), item.bytes)
        assertArrayEquals(jpegBytes, store.itemFile("job", item.id).readBytes())
    }

    @Test fun everyFailureIsSaidInWordsAndLeavesNoFile() {
        val failures = mapOf<String, HeicConverter>(
            "damaged" to HeicConverter { _, jpeg -> jpeg.writeBytes(byteArrayOf(1)); throw IOException("Input was incomplete") },
            "odd" to HeicConverter { _, _ -> throw IllegalArgumentException("native text") },
            "empty" to HeicConverter { _, _ -> },
            "memory" to HeicConverter { _, _ -> throw OutOfMemoryError() },
        )
        for ((name, converter) in failures) {
            val phone = phoneWith(heicBytes, "IMG_1.HEIC", "image/heic")
            val expected = if (name == "memory") HeicPhotos.TOO_LARGE else HeicPhotos.UNREADABLE

            // IllegalArgumentException is the kind whose words every photo page shows.
            val picking = runCatching { picked(phone, converter) }.exceptionOrNull()
            assertTrue(name, picking is IllegalArgumentException)
            assertEquals(name, expected, picking!!.message)

            val sharing = runCatching { shared(phone, converter) }.exceptionOrNull()
            assertTrue(name, sharing is IllegalArgumentException)
            assertEquals(name, "IMG_1.HEIC: $expected Nothing was sent.", sharing!!.message)

            assertEquals(name, emptyList<String>(), leftovers())
            assertFalse(name, store.itemFile("job", "p1").exists())
        }
    }

    @Test fun aJpegThatIsStillTooLargeIsRefusedInWords() {
        val huge = HeicConverter { _, jpeg -> jpeg.writeBytes(ByteArray(CompanionPhotos.MAX_IMAGE_BYTES.toInt() + 1)) }
        val error = runCatching { picked(phoneWith(heicBytes, "a.heic", "image/heic"), huge) }.exceptionOrNull()
        assertEquals(HeicPhotos.TOO_LARGE, error?.message)
        assertEquals(emptyList<String>(), leftovers())
    }

    @Test fun twoPortalsNeverMeanTwoOpenPhotosAtOnce() {
        val open = AtomicInteger()
        val most = AtomicInteger()
        val slow = HeicConverter { _, jpeg ->
            most.accumulateAndGet(open.incrementAndGet()) { a, b -> maxOf(a, b) }
            Thread.sleep(30)
            jpeg.writeBytes(converted)
            open.decrementAndGet()
        }
        val done = AtomicInteger()
        val phones = List(4) { phoneWith(heicBytes, "IMG_1.HEIC", "image/heic") }
        phones.map { phone -> thread { picked(phone, slow); done.incrementAndGet() } }.forEach { it.join() }
        assertEquals(4, done.get())
        assertEquals(1, most.get())
    }

    @Test fun leftoversOfAnEarlierRunGoAndNothingElse() {
        val now = System.currentTimeMillis()
        fun cached(name: String, age: Long) = File(cache, name).apply { writeText("x"); setLastModified(now - age) }
        cached("companion-heic-1.tmp", 60_000)
        cached("companion-image-1.tmp", 60_000)
        cached("companion-heic-2.tmp", -60_000)
        cached("other.tmp", 60_000)
        HeicPhotos.removeLeftovers(cache, before = now)
        assertEquals(setOf("companion-heic-2.tmp", "other.tmp"), leftovers().toSet())
    }

    @Test fun onlyARealCaptureDateIsCarriedOver() {
        assertTrue(HeicPhotos.isCaptureDate("2020:02:03 04:05:06"))
        assertFalse(HeicPhotos.isCaptureDate("    :  :     :  :  "))
        assertFalse(HeicPhotos.isCaptureDate("2020:02:03 04:05:06 somewhere"))
    }
}
