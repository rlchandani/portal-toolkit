/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.portalinstaller.share

import com.portalinstaller.data.companion.AlbumHousehold
import com.portalinstaller.data.companion.CompanionClient
import com.portalinstaller.data.companion.CompanionUpload
import com.portalinstaller.data.companion.SharedAlbum
import com.portalinstaller.data.companion.SharingMemory
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The share sheet's own queue and sender against Portals that share their album. */
@OptIn(ExperimentalCoroutinesApi::class)
class ShareAlbumTest {
    private val rooms = listOf(ShareRoom("a", "Kitchen"), ShareRoom("b", "Living Area"), ShareRoom("c", "Bedroom"))
    private val items = listOf(ShareItem("1", "1.jpg", 3_000_000), ShareItem("2", "2.jpg", 4_000_000))
    private val home = AlbumHousehold("a", "b", "c")
    private var network = PhoneNetwork.WIFI
    private var now = 1_000_000L
    private val memory = SharingMemory(clock = { now })
    private val events = object : ShareEvents {
        val log = mutableListOf<String>()
        override fun held(job: ShareJob) { log += "held" }
        override fun following(job: ShareJob) { log += "following" }
        override fun finished(job: ShareJob) { log += "finished" }
    }

    private fun content(item: ShareItem) = item.id.repeat(item.bytes.toInt())
    private fun sender() = ShareSender(CompanionClient(home), sessionFor = { home.session(it) },
        uploads = { _, item -> CompanionUpload(item.name, "image/jpeg", item.bytes) { content(item).byteInputStream() } },
        network = { network }, memory = memory)
    private var stored = ""
    private fun TestScope.runner(saved: List<ShareJob> = emptyList()) =
        ShareRunner(sender(), this, persist = { stored = ShareJobCodec.encode(it) }, events = events, initial = saved)
    private fun job(rooms: List<ShareRoom> = this.rooms, items: List<ShareItem> = this.items) =
        ShareJob("j", ShareKind.PHOTOS, "Phone", 0, rooms, items)
    private fun TestScope.spreadAfter(ms: Long) = launch { delay(ms); home.spread() }
    private fun uploads() = home.portals.values.map { it.uploads }
    private fun assertEachPhotoOnceEverywhere() = home.portals.values.forEach { portal ->
        assertTrue(portal.name, items.map(::content).sorted() == portal.files.values.sorted())
    }

    @Test fun onePortalGetsThePhotosAndTheOthersCopyThem() = runTest {
        val r = runner()
        r.start(job()); advanceTimeBy(1_000)
        val now = r.job("j")!!
        assertEquals("On Kitchen", ShareCopy.row(now, rooms[0], items[0]))
        assertEquals("Follows from Kitchen", ShareCopy.row(now, rooms[1], items[0]))
        assertEquals("On Kitchen. Living Area and Bedroom follow.", ShareCopy.headline(now).title)
        assertFalse(now.summary().done)
        assertEquals(listOf("following"), events.log)

        spreadAfter(20_000); advanceUntilIdle()
        assertEquals(listOf(2, 0, 0), uploads())
        assertEachPhotoOnceEverywhere()
        assertTrue(r.job("j")!!.summary().allConfirmed)
        assertEquals("the sender is named on every Portal", listOf(2, 2, 2), home.portals.values.map { it.fresh })
        assertEquals(listOf("following", "finished"), events.log)
    }

    @Test fun aPortalThatNeverCopiesIsSentThePhotosByThePhone() = runTest {
        val r = runner()
        r.start(job()); advanceUntilIdle()
        assertEquals(listOf(2, 2, 2), uploads())
        assertTrue(r.job("j")!!.summary().allConfirmed)
        home.spread()
        assertEachPhotoOnceEverywhere()
    }

    @Test fun afterWaitingInVainThePhoneSendsToEachPortalForADay() = runTest {
        val r = runner()
        r.start(job()); advanceUntilIdle()
        assertTrue(testScheduler.currentTime >= SharedAlbum.PATIENCE_MS)
        fun again(id: String) = job().copy(id = id, items = items.map { it.copy(name = "$id-${it.name}") })
        val before = testScheduler.currentTime
        r.start(again("k")); advanceUntilIdle()
        assertEquals(before, testScheduler.currentTime)
        assertEquals(listOf(4, 4, 4), uploads())
        now += SharingMemory.DAY_MS
        r.start(again("m")); advanceTimeBy(1_000)
        assertEquals("tried again", listOf(6, 4, 4), uploads())
        assertEquals(ItemStatus.FOLLOWING, r.job("m")!!.state("b", "1").status)
        r.stop("m"); advanceUntilIdle()
    }

    @Test fun aSmallPhotoGoesToEachPortalWithoutAskingAnything() = runTest {
        val r = runner()
        r.start(job(items = listOf(ShareItem("1", "1.jpg", 10)))); advanceUntilIdle()
        assertEquals(listOf(1, 1, 1), uploads())
        assertEquals(0, testScheduler.currentTime)
        assertFalse(home.requests.any { it.url.contains("/settings") })
    }

    @Test fun aSmallPhotoIsNotDoubledOnAPortalThatWasOff() = runTest {
        home["b"].on = false
        val r = runner()
        r.start(job(rooms.take(2), listOf(ShareItem("1", "1.jpg", 10)))); advanceUntilIdle()
        home["b"].on = true
        home.spread()
        r.resumeHeld(); advanceUntilIdle()
        assertEquals(0, home["b"].uploads)
        assertEquals(listOf("1.jpg"), home["b"].files.keys.toList())
        assertTrue(r.job("j")!!.summary().allConfirmed)
    }

    @Test fun aPortalThatWasOffHasThemOnceWhicheverWayTheyCame() = runTest {
        home["c"].on = false
        val r = runner()
        r.start(job()); spreadAfter(20_000); advanceUntilIdle()
        assertEquals(listOf(2, 0, 0), uploads())
        assertEquals(ItemStatus.HELD, r.job("j")!!.state("c", "1").status)
        home["c"].on = true
        // It copied the first one before the phone noticed that it is back.
        home["c"].files["1.jpg"] = content(items[0])
        r.resumeHeld(); advanceUntilIdle()
        assertEquals(1, home["c"].uploads)
        assertEachPhotoOnceEverywhere()
        assertTrue(r.job("j")!!.summary().allConfirmed)
    }

    @Test fun aPortalThatGoesOffWhileItFollowsIsServedWhenItIsBack() = runTest {
        val r = runner()
        r.start(job(rooms.take(2))); advanceTimeBy(1_000)
        home["b"].on = false
        advanceUntilIdle()
        assertEquals(ItemStatus.HELD, r.job("j")!!.state("b", "1").status)
        assertEquals("held", events.log.last())
        home["b"].on = true
        r.resumeHeld(); advanceUntilIdle()
        assertEquals(2, home["b"].uploads)
        assertTrue(r.job("j")!!.summary().allConfirmed)
        assertFalse("that it was off says nothing about the way between them", memory.hasFailed(listOf("a", "b")))
    }

    @Test fun aSharingSwitchThatIsOffKeepsEverythingAsBefore() = runTest {
        home["b"].sharesAlbum = false
        val r = runner()
        r.start(job()); advanceUntilIdle()
        assertEquals(listOf(2, 2, 2), uploads())
        assertEquals(0, testScheduler.currentTime)
        assertTrue(r.job("j")!!.shared.isEmpty())
    }

    @Test fun aPortalThatTakesNothingFromPhonesIsStillRefusedByName() = runTest {
        home["b"].takesShares = false
        val r = runner()
        r.start(job()); spreadAfter(20_000); advanceUntilIdle()
        assertEquals(listOf(2, 0, 0), uploads())
        assertEquals("Sharing is turned off on B.", r.job("j")!!.state("b", "1").reason)
        assertEquals(ItemStatus.CONFIRMED, r.job("j")!!.state("c", "1").status)
    }

    @Test fun aNameThatIsTakenByAnotherPhotoIsSentToEachPortal() = runTest {
        val old = "x".repeat(3_000_000)
        home["b"].files["1.jpg"] = old
        val r = runner()
        r.start(job(rooms.take(2))); spreadAfter(20_000); advanceUntilIdle()
        val b = home["b"].files
        assertTrue("the old photo stays", b["1.jpg"] == old)
        assertEquals(1, b.values.count { it == content(items[0]) })
        assertEquals("refused, then sent under its own name; the other photo follows", 2, home["b"].uploads)
        assertTrue(r.job("j")!!.summary().allConfirmed)
    }

    @Test fun stoppingSendsNothingLater() = runTest {
        val r = runner()
        r.start(job(rooms.take(2))); advanceTimeBy(1_000)
        r.stop("j"); advanceUntilIdle()
        assertEquals(0, home["b"].uploads)
        assertEquals("Not sent. It may still come from Kitchen.", ShareCopy.row(r.job("j")!!, rooms[1], items[0]))
        // Retry after it did come: nothing is sent twice.
        home.spread()
        r.retryFailed("j"); advanceUntilIdle()
        assertEquals(0, home["b"].uploads)
        assertTrue(r.job("j")!!.summary().allConfirmed)
    }

    @Test fun afterARestartThePhoneStillSeesToIt() = runTest {
        val first = runner()
        first.start(job(rooms.take(2))); advanceTimeBy(1_000)
        val saved = ShareJobCodec.decode(ShareJobCodec.encode(first.jobs.value))
        assertEquals(first.jobs.value, saved)
        first.dismiss("j"); advanceUntilIdle()
        val second = runner(saved)
        assertTrue(second.job("j")!!.isUnfinished())
        second.resumeHeld(); advanceUntilIdle()
        assertEquals(2, home["b"].uploads)
        assertTrue(second.job("j")!!.summary().allConfirmed)
    }

    /** Killed after the Portal stored the photo and before the phone knew: what was saved then decides. */
    @Test fun killedDuringTheUploadThePhotoIsNowhereTwice() = runTest {
        var atUpload = ""
        var toldBefore = emptyList<String>()
        home["a"].onStored = { if (atUpload.isEmpty()) { atUpload = stored; toldBefore = events.log.toList() } }
        val first = runner()
        first.start(job()); advanceTimeBy(1)
        assertEquals("Android was asked to come back before the first upload", listOf("following"), toldBefore)
        first.dismiss("j"); advanceUntilIdle()
        home["a"].files.remove("2.jpg") // it was not sent yet at that moment
        home.spread(between = listOf("a", "b"))

        val second = runner(ShareJobCodec.decode(atUpload))
        assertEquals(ItemStatus.UNCONFIRMED, second.job("j")!!.state("a", "1").status)
        second.resumeHeld(); advanceUntilIdle()
        home.spread()
        assertEachPhotoOnceEverywhere()
        assertEquals("b had the first one from a already", 0, home["b"].files.keys.count { it.startsWith("1-") })
    }

    @Test fun killedWhileThePhoneSendsWhatDidNotComeItGoesOnLater() = runTest {
        home["a"].files["1.jpg"] = content(items[0])
        val saved = job(rooms.take(2), items.take(1)).copy(shared = setOf("1"))
            .with("a", "1", ItemState(ItemStatus.CONFIRMED, items[0].bytes, portalPath = "${AlbumHousehold.ALBUM}/1.jpg"))
            .with("b", "1", ItemState(ItemStatus.WAITING))
        val r = runner(ShareJobCodec.decode(ShareJobCodec.encode(listOf(saved))))
        r.resumeHeld(); advanceUntilIdle()
        assertEquals(listOf(0, 1, 0), uploads())
        assertTrue(r.job("j")!!.summary().allConfirmed)
        assertFalse("Android need not come back", r.job("j")!!.isUnfinished())
    }

    @Test fun aFirstPortalThatWentOffIsNotBlamedOnTheWayBetweenThem() = runTest {
        val r = runner()
        r.start(job(rooms.take(2))); advanceTimeBy(1_000)
        home["a"].on = false
        advanceUntilIdle()
        assertEquals(2, home["b"].uploads)
        assertFalse(memory.hasFailed(listOf("a", "b")))
    }

    @Test fun aPhotoDeletedBeforeTheOthersCopiedItDoesNotComeBack() = runTest {
        val r = runner()
        r.start(job(rooms.take(2))); advanceTimeBy(1_000)
        home["a"].files.remove("1.jpg")
        advanceUntilIdle()
        assertEquals("only the photo that is still there", listOf("2.jpg"), home["b"].files.keys.toList())
        assertEquals("Not sent. It was deleted on Kitchen.", ShareCopy.row(r.job("j")!!, rooms[1], items[0]))
        assertEquals("1.jpg for Living Area: Not sent. It was deleted on Kitchen.", ShareCopy.headline(r.job("j")!!).body)
        // Asked for once more, it is sent.
        r.retryFailed("j"); advanceUntilIdle()
        assertEquals(setOf("1.jpg", "2.jpg"), home["b"].files.keys)
    }

    @Test fun aNameThisShareMadeUpIsLookedForOnAPortalThatWasOff() = runTest {
        home["a"].files["1.jpg"] = "an older photo"
        home["b"].on = false
        val r = runner()
        r.start(job(rooms.take(2))); advanceUntilIdle()
        home["b"].on = true
        home.spread()
        r.resumeHeld(); advanceUntilIdle()
        assertEquals(1, home["b"].files.values.count { it == content(items[0]) })
        assertTrue(r.job("j")!!.summary().allConfirmed)
    }

    @Test fun awayFromHomeNoPortalIsAsked() = runTest {
        network = PhoneNetwork.OTHER
        val r = runner()
        r.start(job()); advanceUntilIdle()
        assertTrue(home.requests.isEmpty())
        network = PhoneNetwork.WIFI
        r.resumeHeld(); spreadAfter(20_000); advanceUntilIdle()
        assertEquals("back home they share as usual", listOf(2, 0, 0), uploads())
        assertEachPhotoOnceEverywhere()
    }
}
