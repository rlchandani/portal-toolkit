/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.portalinstaller.share

import android.content.ContentResolver
import android.content.Context
import android.database.Cursor
import android.net.Uri
import com.portalinstaller.data.companion.CompanionPhotos
import com.portalinstaller.data.companion.HeicConverter
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.nio.file.Files
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito
import org.mockito.stubbing.Answer

/** One photo that can't be sent doesn't hold up the others. */
class ShareStagingTest {
    private class Shared(val name: String?, val bytes: ByteArray? = null, val error: Exception? = null)

    private val folder: File = Files.createTempDirectory("staging").toFile()
    private val cache = File(folder, "cache").apply { mkdirs() }
    private val store = ShareJobStore(File(folder, "jobs"))
    private val jpeg = byteArrayOf(-1, -40, -1, -32) + ByteArray(100)
    private val heic = byteArrayOf(0, 0, 0, 16) + "ftypheic".toByteArray() + ByteArray(40)
    private val tooLarge = byteArrayOf(-1, -40, -1, -32) + ByteArray(CompanionPhotos.MAX_IMAGE_BYTES.toInt())
    private val damaged = HeicConverter { _, _ -> throw IOException("incomplete") }

    @After fun cleanUp() { folder.deleteRecursively() }

    private fun stage(vararg shared: Shared, converter: HeicConverter = damaged): StagedPhotos {
        val photos = shared.associateBy { Mockito.mock(Uri::class.java) }
        val details = photos.mapValues { (_, photo) ->
            Mockito.mock(Cursor::class.java, Answer<Any?> { call ->
                when (call.method.name) {
                    "moveToFirst" -> true
                    "getColumnIndex" -> 0
                    "getString" -> photo.name
                    else -> null
                }
            })
        }
        val resolver = Mockito.mock(ContentResolver::class.java, Answer<Any?> { call ->
            when (call.method.name) {
                "query" -> details[call.arguments[0] as Uri]
                "openInputStream" -> photos.getValue(call.arguments[0] as Uri).let { photo ->
                    photo.error?.let { throw it }
                    photo.bytes?.let { ByteArrayInputStream(it) }
                }
                else -> null
            }
        })
        val context = Mockito.mock(Context::class.java)
        Mockito.`when`(context.applicationContext).thenReturn(context)
        Mockito.`when`(context.contentResolver).thenReturn(resolver)
        Mockito.`when`(context.cacheDir).thenReturn(cache)
        return ShareStaging.stage(context, photos.keys.toList(), store, "job", converter)
    }

    @Test fun theOthersGoAndEachRefusedPhotoHasItsReason() {
        val staged = stage(
            Shared("a.jpg", jpeg),
            Shared("b.HEIC", heic),
            Shared("c.jpg", tooLarge),
            Shared("d.jpg", ByteArray(0)),
            Shared("e.jpg", error = SecurityException("Permission Denial content://x")),
            Shared(null, bytes = null),
            Shared("g.jpg", jpeg),
        )
        assertEquals(listOf("a.jpg", "b.HEIC", "c.jpg", "d.jpg", "e.jpg", "Photo 6", "g.jpg"), staged.items.map { it.name })
        assertEquals(setOf("p2", "p3", "p4", "p5", "p6"), staged.refused.keys)
        assertTrue(staged.refused.getValue("p2").contains("HEIC"))
        assertTrue(staged.refused.getValue("p3").contains("20 MiB"))
        assertTrue(staged.refused.getValue("p4").contains("empty"))
        assertFalse(staged.refused.values.any { "content://" in it })
        for (item in staged.items) {
            val file = store.itemFile("job", item.id)
            assertEquals(item.name, item.id !in staged.refused, file.exists())
            if (file.exists()) assertEquals(jpeg.size.toLong(), item.bytes)
        }
        assertEquals("no half-done copies", 0, cache.list()!!.size)
    }

    @Test fun anotherShareSavingMeanwhileLeavesTheseCopiesAlone() {
        val staged = stage(Shared("a.jpg", jpeg))
        store.save(emptyList())
        assertTrue(store.itemFile("job", staged.items.single().id).exists())
    }

    @Test fun aRefusedPhotoDoesNotUseUpItsName() {
        assertEquals(listOf("a.jpg", "a.jpg", "a-3.jpg"),
            stage(Shared("a.jpg", tooLarge), Shared("a.jpg", jpeg), Shared("a.jpg", jpeg)).items.map { it.name })
    }

    @Test fun whenNoneCanBeSentNothingStartsAndTheReasonIsShown() {
        val error = runCatching { stage(Shared("a.HEIC", heic), Shared("b.jpg", tooLarge)) }.exceptionOrNull()!!
        val words = ShareFailures.readProblem(error)
        assertTrue(words, words.startsWith("None of these 2 photos can be sent. a.HEIC: "))
        assertTrue(words, words.endsWith("Nothing was sent."))
    }

    @Test fun aShareThatMayNotBeOpenedAtAllKeepsItsOwnWords() {
        val denied = SecurityException("Permission Denial")
        assertSame(denied, runCatching { stage(Shared("a.jpg", error = denied), Shared("b.jpg", error = denied)) }.exceptionOrNull())
    }
}
