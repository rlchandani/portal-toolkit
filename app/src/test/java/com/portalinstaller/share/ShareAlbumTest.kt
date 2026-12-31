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
    private val items = listOf(ShareItem("1", "1.jpg", 10), ShareItem("2", "2.jpg", 20))
    private val home = AlbumHousehold("a", "b", "c")
    private var network = PhoneNetwork.WIFI
    private val events = object : ShareEvents {
        val log = mutableListOf<String>()
        override fun held(job: ShareJob) { log += "held" }
        override fun following(job: ShareJob) { log += "following" }
        override fun finished(job: ShareJob) { log += "finished" }
    }

    private fun content(item: ShareItem) = item.id.repeat(item.bytes.toInt())
    private fun sender() = ShareSender(CompanionClient(home), sessionFor = { home.session(it) },
        uploads = { _, item -> CompanionUpload(item.name, "image/jpeg", item.bytes) { content(item).byteInputStream() } },
        network = { network })
    private fun TestScope.runner(saved: List<ShareJob> = emptyList()) =
        ShareRunner(sender(), this, persist = {}, events = events, initial = saved)
    private fun job(rooms: List<ShareRoom> = this.rooms, items: List<ShareItem> = this.items) =
        ShareJob("j", ShareKind.PHOTOS, "Phone", 0, rooms, items)
    private fun TestScope.spreadAfter(ms: Long) = launch { delay(ms); home.spread() }
    private fun uploads() = home.portals.values.map { it.uploads }
    private fun assertEachPhotoOnceEverywhere() = home.portals.values.forEach { portal ->
        assertEquals(portal.name, items.map(::content).sorted(), portal.files.values.sorted())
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
        home["b"].files["1.jpg"] = "another photo of ten".take(10)
        val r = runner()
        r.start(job(rooms.take(2))); spreadAfter(20_000); advanceUntilIdle()
        val b = home["b"].files
        assertEquals("the old photo stays", "another ph", b["1.jpg"])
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
