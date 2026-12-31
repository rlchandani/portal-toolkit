/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.portalinstaller.data.companion

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Photos page: one Portal gets each photo, the others copy it from there. */
@OptIn(ExperimentalCoroutinesApi::class)
class CompanionGroupSharingTest {
    private val published = mutableListOf<GroupOperation>()
    private val last get() = published.last()
    private fun statuses(operation: GroupOperation = last) = operation.items.map { it.status }

    private var now = 1_000_000L
    private val memory = SharingMemory(clock = { now })

    private fun TestScope.group(home: AlbumHousehold) = CompanionGroupController(CompanionClient(home), backgroundScope,
        UnconfinedTestDispatcher(testScheduler), { true }, { published += it.last() }, memory = memory)
    private fun targets(home: AlbumHousehold) = CompanionTargets(home.portals.keys.map { home.session(it) })
    private fun photo(name: String, content: String = "bytes of $name", fixedName: Boolean = false, size: Long? = 6_000_000) =
        PhotoUploadSource("Image", { size }) {
        CompanionUpload(name, "image/jpeg", content.length.toLong(), fixedName = fixedName) { content.byteInputStream() }
    }
    private fun TestScope.spreadAfter(home: AlbumHousehold, ms: Long) = backgroundScope.launch { delay(ms); home.spread() }

    @Test fun aNewPhotoIsSentOnceAndEveryPortalHasItOnce() = runTest {
        val home = AlbumHousehold("a", "b", "c")
        spreadAfter(home, 20_000)
        group(home).photos(targets(home), listOf(photo("1.jpg"), photo("2.jpg"))) {}.join()
        assertEquals(listOf(2, 0, 0), home.portals.values.map { it.uploads })
        home.portals.values.forEach { assertEquals(setOf("1.jpg", "2.jpg"), it.files.keys) }
        assertTrue(statuses().all { it == GroupWorkStatus.SUCCEEDED })
        // Before that, the person saw who has them and where the others get them.
        val between = published.first { op -> op.items.any { it.status == GroupWorkStatus.FOLLOWING } && !op.sending }
        assertEquals(List(2) { GroupWorkStatus.SUCCEEDED } + List(4) { GroupWorkStatus.FOLLOWING }, statuses(between))
        assertEquals("Copies it from A, usually within a minute.", between.items.last().detail)
        assertTrue(between.running)
    }

    @Test fun whatDoesNotComeIsSentAfterAll() = runTest {
        val home = AlbumHousehold("a", "b", "c")
        backgroundScope.launch { delay(20_000); home.spread(between = listOf("a", "b")) }
        group(home).photos(targets(home), listOf(photo("1.jpg"))) {}.join()
        assertEquals(listOf(1, 0, 1), home.portals.values.map { it.uploads })
        assertTrue(statuses().all { it == GroupWorkStatus.SUCCEEDED })
        home.spread()
        home.portals.values.forEach { assertEquals(setOf("1.jpg"), it.files.keys) }
    }

    @Test fun aHouseholdWhosePortalsDoNotReachEachOtherWaitsOnceADay() = runTest {
        val home = AlbumHousehold("a", "b", "c")
        val group = group(home)
        group.photos(targets(home), listOf(photo("1.jpg"))) {}.join()
        assertTrue("waited", testScheduler.currentTime >= SharedAlbum.PATIENCE_MS)
        assertEquals(listOf(1, 1, 1), home.portals.values.map { it.uploads })

        val before = testScheduler.currentTime
        group.photos(targets(home), listOf(photo("2.jpg"))) {}.join()
        assertEquals(before, testScheduler.currentTime)
        assertEquals(listOf(2, 2, 2), home.portals.values.map { it.uploads })

        now += SharingMemory.DAY_MS
        spreadAfter(home, 20_000)
        group.photos(targets(home), listOf(photo("3.jpg"))) {}.join()
        assertEquals("tried again", listOf(3, 2, 2), home.portals.values.map { it.uploads })
    }

    @Test fun aLittleIsSentToEachPortalWithoutAskingAnything() = runTest {
        for (sizes in listOf(listOf(3_000_000L), listOf(2_000_000L, 3_000_000L), listOf(null))) {
            val home = AlbumHousehold("a", "b")
            group(home).photos(targets(home), sizes.mapIndexed { i, size -> photo("$i.jpg", size = size) }) {}.join()
            assertEquals(List(2) { sizes.size }, home.portals.values.map { it.uploads })
            assertFalse(home.requests.any { it.url.contains("/settings") })
        }
        // Together they are worth it.
        val home = AlbumHousehold("a", "b")
        spreadAfter(home, 20_000)
        group(home).photos(targets(home), listOf(photo("1.jpg", size = 3_000_000), photo("2.jpg", size = 3_000_000))) {}.join()
        assertEquals(listOf(2, 0), home.portals.values.map { it.uploads })
    }

    @Test fun withoutSharingEveryPortalIsSentThePhotoAtOnce() = runTest {
        for (change in listOf<(AlbumHousehold.Portal) -> Unit>({ it.sharesAlbum = false }, { it.knowsSharing = false })) {
            val home = AlbumHousehold("a", "b", "c").apply { change(this["b"]) }
            group(home).photos(targets(home), listOf(photo("1.jpg"))) {}.join()
            assertEquals(listOf(1, 1, 1), home.portals.values.map { it.uploads })
            assertEquals(0, testScheduler.currentTime)
        }
    }

    @Test fun aPortalWithTooLittleSpaceIsSentThePhoto() = runTest {
        val home = AlbumHousehold("a", "b", "c").apply { this["b"].freeBytes = 100L * 1024 * 1024 }
        spreadAfter(home, 20_000)
        group(home).photos(targets(home), listOf(photo("1.jpg"))) {}.join()
        assertEquals(listOf(1, 1, 0), home.portals.values.map { it.uploads })
        home.portals.values.forEach { assertEquals(setOf("1.jpg"), it.files.keys) }
    }

    @Test fun aPortalThatWasOffIsNotSentWhatItCopiedMeanwhile() = runTest {
        val home = AlbumHousehold("a", "b", "c").apply { this["c"].on = false }
        spreadAfter(home, 20_000)
        val group = group(home)
        group.photos(targets(home), listOf(photo("1.jpg"))) {}.join()
        assertEquals(listOf(GroupWorkStatus.SUCCEEDED, GroupWorkStatus.SUCCEEDED, GroupWorkStatus.FAILED), statuses())
        home["c"].on = true
        home.spread()
        group.retry(last.id).join()
        assertEquals(0, home["c"].uploads)
        assertEquals(setOf("1.jpg"), home["c"].files.keys)
        assertTrue(statuses().all { it == GroupWorkStatus.SUCCEEDED })
    }

    @Test fun whatTheFirstPortalRefusesGoesToTheOthersAtOnce() = runTest {
        val home = AlbumHousehold("a", "b", "c").apply { this["a"].refuses = true }
        group(home).photos(targets(home), listOf(photo("1.jpg"))) {}.join()
        assertEquals(listOf(1, 1, 1), home.portals.values.map { it.uploads })
        assertEquals(listOf(GroupWorkStatus.FAILED, GroupWorkStatus.SUCCEEDED, GroupWorkStatus.SUCCEEDED), statuses())
        assertEquals(0, testScheduler.currentTime)
    }

    @Test fun aLostAnswerNeitherLosesNorDoublesThePhoto() = runTest {
        val home = AlbumHousehold("a", "b").apply { this["a"].losesReplies = true }
        group(home).photos(targets(home), listOf(photo("1.jpg"))) {}.join()
        assertEquals(listOf(GroupWorkStatus.UNCONFIRMED, GroupWorkStatus.SUCCEEDED), statuses())
        home.spread()
        home.portals.values.forEach { assertEquals(setOf("1.jpg"), it.files.keys) }
    }

    /** The first Portal still has a HEIC sent earlier; the second deleted it, and never copies it again by itself. */
    @Test fun aConvertedPhotoThatIsThereAlreadyIsSentToWhoeverLacksIt() = runTest {
        val name = "IMG_1-${"1a2b3c4d".repeat(4)}.jpg"
        val home = AlbumHousehold("a", "b").apply { this["a"].files[name] = "jpeg" }
        group(home).photos(targets(home), listOf(photo(name, "jpeg", fixedName = true))) {}.join()
        assertEquals(listOf(0, 1), home.portals.values.map { it.uploads })
        home.portals.values.forEach { assertEquals(mapOf(name to "jpeg"), it.files.toMap()) }
        assertTrue(statuses().all { it == GroupWorkStatus.SUCCEEDED })
        assertEquals(0, testScheduler.currentTime)
    }

    @Test fun anotherPhotoOfThatNameAndSizeIsNotTakenForACopy() = runTest {
        val home = AlbumHousehold("a", "b").apply { this["b"].files["1.jpg"] = "old" }
        group(home).photos(targets(home), listOf(photo("1.jpg", "new"))) {}.join()
        assertEquals(listOf(GroupWorkStatus.SUCCEEDED, GroupWorkStatus.FAILED), statuses())
        assertEquals("old", home["b"].files["1.jpg"])
    }

    @Test fun aPhotoDeletedBeforeTheOthersCopiedItDoesNotComeBack() = runTest {
        val home = AlbumHousehold("a", "b", "c")
        backgroundScope.launch { delay(20_000); home.spread(between = listOf("a", "b")); home["a"].files.clear() }
        group(home).photos(targets(home), listOf(photo("1.jpg"))) {}.join()
        assertEquals(0, home["c"].uploads)
        assertEquals("Not sent. It was deleted on A.", last.items.last().detail)
        assertFalse(memory.hasFailed(listOf("a", "c")))
    }

    @Test fun aFirstPortalThatWentOffIsNotBlamedOnTheWayBetweenThem() = runTest {
        val home = AlbumHousehold("a", "b")
        backgroundScope.launch { delay(1_000); home["a"].on = false }
        group(home).photos(targets(home), listOf(photo("1.jpg"))) {}.join()
        assertEquals(1, home["b"].uploads)
        assertFalse(memory.hasFailed(listOf("a", "b")))
    }

    @Test fun afterCancellingNothingMoreIsSent() = runTest {
        val home = AlbumHousehold("a", "b")
        val group = group(home)
        val work = group.photos(targets(home), listOf(photo("1.jpg"))) {}
        delay(10_000)
        assertEquals(listOf(GroupWorkStatus.SUCCEEDED, GroupWorkStatus.FOLLOWING), statuses())
        group.cancel(last.id)
        work.join()
        assertEquals(listOf(GroupWorkStatus.SUCCEEDED, GroupWorkStatus.CANCELLED), statuses())
        assertEquals("Not sent by this phone. It may still come from another Portal.", last.items.last().detail)
        assertEquals(0, home["b"].uploads)
        assertFalse(last.running)
    }

    @Test fun aSettingForAPortalThatFollowsDoesNotWait() = runTest {
        val home = AlbumHousehold("a", "b")
        val group = group(home)
        group.photos(targets(home), listOf(photo("1.jpg"))) {}
        delay(1)
        assertEquals(GroupWorkStatus.FOLLOWING, last.items.last().status)
        val before = testScheduler.currentTime
        group.photos(CompanionTargets(listOf(home.session("b"))), listOf(photo("2.jpg"))) {}.join()
        assertEquals(before, testScheduler.currentTime)
        assertEquals(GroupWorkStatus.SUCCEEDED, last.items.single().status)
        assertEquals(setOf("2.jpg"), home["b"].files.keys)
    }
}
