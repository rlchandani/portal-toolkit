/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.portalinstaller.data.companion

import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SharedAlbumTest {
    private val roomy = 2 * SharedAlbum.SPARE_BYTES
    private fun shared(vararg names: String, free: Long = roomy, complete: Boolean = true) =
        AlbumLook.Shared(names.map { CompanionPhoto(it, "${AlbumHousehold.ALBUM}/$it", 1, 1) }, free, complete)

    @Test fun theFirstPortalGetsThePhotosAndTheOthersFollow() {
        val plan = SharedAlbum.plan(linkedMapOf("a" to shared(), "b" to shared(), "c" to shared()), 1, 10)
        assertTrue(plan.on)
        assertEquals(listOf("a", "b", "c"), plan.members)
    }

    @Test fun oneThatDoesNotShareMeansNobodyFollows() {
        val plan = SharedAlbum.plan(linkedMapOf("a" to shared(), "b" to AlbumLook.Separate, "c" to shared()), 1, 10)
        assertFalse(plan.on)
        assertTrue(plan.members.isEmpty())
    }

    @Test fun onlyAPortalThatCanCopyFollows() {
        val unable = listOf(AlbumLook.Unknown, shared(free = SharedAlbum.SPARE_BYTES + 9), shared(complete = false),
            shared(*Array(SharedAlbum.MAX_LISTED) { "$it.jpg" }))
        for (look in unable) {
            assertEquals(listOf("b", "c"), SharedAlbum.plan(linkedMapOf("a" to look, "b" to shared(), "c" to shared()), 1, 10).members)
            val two = SharedAlbum.plan(linkedMapOf("a" to look, "b" to shared()), 1, 10)
            assertTrue("one of them may still copy it later", two.on)
            assertTrue(two.members.isEmpty())
        }
        assertFalse(SharedAlbum.plan(mapOf("a" to AlbumLook.Unknown, "b" to AlbumLook.Unknown), 1, 10).on)
    }

    @Test fun aNameThatIsInUseAnywhereIsNotNew() {
        val plan = SharedAlbum.plan(linkedMapOf("a" to shared(), "b" to shared("Beach.JPG")), 1, 10)
        assertFalse(plan.isNew("beach.jpg"))
        assertTrue(plan.isNew("beach2.jpg"))
    }

    @Test fun aCopyHasTheNameOrTheNameWithANumber() {
        assertTrue(SharedAlbum.isCopy("beach.jpg", "beach.jpg"))
        assertTrue(SharedAlbum.isCopy("beach (2).jpg", "beach.jpg"))
        for (other in listOf("beach ().jpg", "beach (x).jpg", "beach (2).png", "beach2.jpg", "my beach (2).jpg", "beach"))
            assertFalse(other, SharedAlbum.isCopy(other, "beach.jpg"))
    }

    @Test fun aPortalIsAskedForItsSwitchItsPhotosAndItsSpace() = runTest {
        val home = AlbumHousehold("a").apply { this["a"].files["x.jpg"] = "123" }
        val album = SharedAlbum(CompanionClient(home))
        val look = album.look(home.session("a")) as AlbumLook.Shared
        assertEquals(listOf("x.jpg"), look.photos.map { it.name })
        assertEquals(home["a"].freeBytes, look.freeBytes)
        assertTrue(look.complete)

        home["a"].sharesAlbum = false
        assertEquals(AlbumLook.Separate, album.look(home.session("a")))
        home["a"].knowsSharing = false
        assertEquals(AlbumLook.Separate, album.look(home.session("a")))
        home["a"].on = false
        assertEquals(AlbumLook.Unknown, album.look(home.session("a")))
        val elsewhere = CompanionSession(home.session("a").device.copy(photoFolder = "/sdcard/DCIM"), "t")
        assertEquals(AlbumLook.Separate, album.look(elsewhere))
    }

    @Test fun anAddressThatIsAnotherPortalsNowSaysNothing() = runTest {
        val home = AlbumHousehold("a")
        val moved = CompanionSession(home.session("a").device.copy(id = "b"), "t")
        assertEquals(AlbumLook.Unknown, SharedAlbum(CompanionClient(home)).look(moved))
    }

    @Test fun aPortalThatDoesNotAnswerIsNotWaitedForLong() = runTest {
        val silent = SharedAlbum(CompanionClient(CompanionTransport { awaitCancellation() }))
        assertEquals(AlbumLook.Unknown, silent.look(AlbumHousehold("a").session("a")))
        assertTrue(testScheduler.currentTime <= 5_000)
    }

    @Test fun aPhotoIsGoneOnlyWhenThePortalListsEverythingAndItIsNotThere() = runTest {
        val home = AlbumHousehold("a").apply { this["a"].files["x.jpg"] = "123" }
        val album = SharedAlbum(CompanionClient(home))
        val there = SharedPhoto("x.jpg", 3)
        val missing = SharedPhoto("y.jpg", 3)
        assertEquals(setOf(missing), album.gone(home.session("a"), listOf(there, missing)))
        home["a"].truncated = true
        assertTrue(album.gone(home.session("a"), listOf(missing)).isEmpty())
        home["a"].truncated = false
        home["a"].on = false
        assertTrue(album.gone(home.session("a"), listOf(missing)).isEmpty())
    }

    @Test fun aCopyIsFoundOnlyWithExactlyTheSameSize() = runTest {
        val home = AlbumHousehold("a").apply { this["a"].files += mapOf("x.jpg" to "other", "x (2).jpg" to "123") }
        val album = SharedAlbum(CompanionClient(home))
        assertEquals("${AlbumHousehold.ALBUM}/x (2).jpg", album.find(home.session("a"), SharedPhoto("x.jpg", 3)))
        assertNull(album.find(home.session("a"), SharedPhoto("x.jpg", 4)))
        home["a"].on = false
        assertNull(album.find(home.session("a"), listOf(SharedPhoto("x.jpg", 3))))
    }
}
