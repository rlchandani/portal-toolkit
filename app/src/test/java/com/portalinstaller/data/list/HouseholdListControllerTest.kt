/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.portalinstaller.data.list

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class HouseholdListControllerTest {
    private class MemoryStore : HouseholdListStore {
        var queue = emptyList<PendingAction>()
        var snapshot: ListSnapshot? = null
        override fun loadQueue() = queue
        /** Every state that was on disk, as (names in the queue, names that found no room). */
        val onDisk = mutableListOf<Pair<List<String>, List<String>>>()
        private fun note() { onDisk += queue.mapNotNull { it.text } to noRoom?.names.orEmpty() }
        override fun saveQueue(actions: List<PendingAction>) { queue = actions; note() }
        override fun loadSnapshot() = snapshot
        override fun saveSnapshot(snapshot: ListSnapshot) { this.snapshot = snapshot }
        var noRoom: NoRoom? = null
        override fun loadNoRoom() = noRoom
        override fun saveNoRoom(noRoom: NoRoom?) { this.noRoom = noRoom; note() }
    }

    private val fa = FakeListPortal("Family Area")
    private val la = FakeListPortal("Living Area")
    private val store = MemoryStore()
    private var network = NetworkKind.WIFI
    private var seq = 0

    private fun TestScope.controller() = HouseholdListController(
        scope = this, portals = { listOf(fa, la) }, store = store, device = { "Rohit’s Pixel" },
        clock = { 1_000L + seq }, network = { network }, newAid = { "a${++seq}" },
        dispatcher = StandardTestDispatcher(testScheduler))

    @Test fun addSendsToBothPortalsAndShowsUpToDate() = runTest {
        val c = controller(); c.start(); advanceUntilIdle()
        c.add("Milk"); advanceUntilIdle()
        assertEquals(listOf("Milk"), c.state.value.view.open.map { it.text })
        assertTrue(c.state.value.view.waiting.isEmpty())
        assertTrue(store.queue.isEmpty())
        assertEquals("Up to date with both Portals", c.state.value.status.text)
        assertEquals(1, fa.posts.size); assertEquals(1, la.posts.size)
        assertEquals("Added Milk.", c.state.value.snack!!.text)
    }

    @Test fun anEndedPairingOffersPairingAgainAndThenSendsWhatWaited() = runTest {
        fa.ended = true; la.ended = true
        val c = controller(); c.start(); advanceUntilIdle()
        c.add("Milk"); advanceUntilIdle()
        assertEquals(listOf("Family Area", "Living Area"), c.state.value.pairAgain.map { it.name })
        assertEquals(1, store.queue.size)
        fa.ended = false
        c.sync(); advanceUntilIdle()
        assertTrue("the list works again through one Portal", c.state.value.pairAgain.isEmpty())
        assertTrue(store.queue.isEmpty())
        assertEquals("Up to date with Family Area. Living Area needs pairing again.", c.state.value.status.text)
    }

    @Test fun awayFromHomeQueuesThenSendsWithASnackbar() = runTest {
        fa.reachable = false; la.reachable = false; network = NetworkKind.OTHER
        val c = controller(); c.start(); advanceUntilIdle()
        c.add("Lemons"); advanceUntilIdle()
        c.add("Yogurt"); advanceUntilIdle()
        assertEquals(2, store.queue.size)
        assertEquals("Away from home. 2 changes waiting to send.", c.state.value.status.text)
        assertEquals(setOf(HouseholdListIds.itemId("Lemons"), HouseholdListIds.itemId("Yogurt")), c.state.value.view.waiting)
        fa.reachable = true; la.reachable = true; network = NetworkKind.WIFI
        c.onNetworkAvailable(); advanceUntilIdle()
        assertTrue(store.queue.isEmpty())
        assertEquals("Sent 2 changes to both Portals.", c.state.value.snack!!.text)
        assertEquals("Up to date with both Portals", c.state.value.status.text)
    }

    @Test fun whatFoundNoRoomStaysInSightUntilItIsDismissed() = runTest {
        val c = controller(); c.start(); advanceUntilIdle()
        c.add("Eggs"); advanceUntilIdle()
        fa.refuseAdds = "full"; la.refuseAdds = "full"
        c.add("Milk"); advanceUntilIdle()
        assertEquals(NoRoom(listOf("Milk"), true, 1), c.state.value.noRoom)
        assertNull("no longer said to be added", c.state.value.snack)
        assertEquals(listOf("Eggs"), c.state.value.view.open.map { it.text })
        assertTrue(store.queue.isEmpty())
        c.sync(); advanceUntilIdle()
        assertEquals(listOf("Milk"), c.state.value.noRoom!!.names)
        assertEquals("kept on the phone", c.state.value.noRoom, store.noRoom)
        c.dismissNoRoom(); advanceUntilIdle()
        assertNull(c.state.value.noRoom); assertNull(store.noRoom)
    }

    @Test fun whatFoundNoRoomCanBeAddedAgainAtOnce() = runTest {
        fa.reachable = false; la.reachable = false
        val c = controller(); c.start(); advanceUntilIdle()
        listOf("Lemons", "Yogurt", "Rice").forEach { c.add(it); advanceUntilIdle() }
        fa.reachable = true; la.reachable = true; fa.refuseAdds = "full"; la.refuseAdds = "full"
        c.onNetworkAvailable(); advanceUntilIdle()
        assertEquals(listOf("Lemons", "Yogurt", "Rice"), c.state.value.noRoom!!.names)
        assertNull("none of them was sent", c.state.value.snack?.takeIf { it.text.startsWith("Sent") })
        fa.refuseAdds = null; la.refuseAdds = null
        c.addNoRoomAgain(); advanceUntilIdle()
        assertEquals(setOf("Lemons", "Yogurt", "Rice"), c.state.value.view.open.map { it.text }.toSet())
        assertNull(c.state.value.noRoom)
        assertEquals("Added 3 things.", c.state.value.snack!!.text)
    }

    @Test fun anOlderPortalThatOnlySaysInvalidIsNotSilentEither() = runTest {
        fa.refuseAdds = "invalid"; la.refuseAdds = "invalid"
        val c = controller(); c.start(); advanceUntilIdle()
        c.add("Milk"); advanceUntilIdle()
        assertEquals(NoRoom(listOf("Milk"), false, 0), c.state.value.noRoom)
    }

    @Test fun aNameThatFoundNoRoomIsOnDiskAtEveryMoment() = runTest {
        fa.refuseAdds = "full"; la.refuseAdds = "full"
        val c = controller(); c.start(); advanceUntilIdle()
        c.add("Milk"); advanceUntilIdle()
        c.addNoRoomAgain(); advanceUntilIdle()
        fa.refuseAdds = null; la.refuseAdds = null
        val beforeItWasTaken = store.onDisk.toList()
        assertTrue(beforeItWasTaken.size >= 4)
        beforeItWasTaken.forEach { (queued, kept) -> assertTrue("$beforeItWasTaken", "Milk" in queued || "Milk" in kept) }
        assertEquals(listOf("Milk"), c.state.value.noRoom!!.names)
    }

    @Test fun aRefusalLeavesTheUndoOfANewerChange() = runTest {
        val c = controller(); c.start(); advanceUntilIdle()
        c.add("Eggs"); advanceUntilIdle()
        fa.refuseAdds = "full"; la.refuseAdds = "full"
        fa.whileAnswering = { c.remove(HouseholdListIds.itemId("Eggs")) }
        c.add("Milk"); advanceUntilIdle()
        assertEquals(listOf("Milk"), c.state.value.noRoom!!.names)
        assertEquals("Removed Eggs.", c.state.value.snack!!.text)
        c.undo(); advanceUntilIdle()
        assertEquals("restore", fa.posts.last().getJSONArray("actions").getJSONObject(0).getString("op"))
    }

    @Test fun clearingInTheSameBatchCountsAsRoom() = runTest {
        val c = controller(); c.start(); advanceUntilIdle()
        c.add("Eggs"); advanceUntilIdle()
        c.toggle(HouseholdListIds.itemId("Eggs")); advanceUntilIdle()
        fa.reachable = false; la.reachable = false
        c.add("Milk"); advanceUntilIdle()
        c.clearDone(); advanceUntilIdle()
        fa.reachable = true; la.reachable = true; fa.refuseAdds = "full"; la.refuseAdds = "full"
        c.sync(); advanceUntilIdle()
        val n = c.state.value.noRoom!!
        assertEquals("There was no room for Milk. There may be some now.", HouseholdListStatus.noRoom(n, c.state.value.view.open.size, 0))
    }

    @Test fun undoAfterClearingAWholeListBringsEverythingBack() = runTest {
        fa.items = (1..HouseholdListStatus.LIST_MAX).map { i -> org.json.JSONObject().put("id", "h$i").put("text", "Thing $i").put("done", true)
            .put("order", i.toDouble()).put("addedBy", "P").put("addedAt", 1L).put("updatedAt", 1L) }
        la.reachable = false
        val c = controller(); c.start(); advanceUntilIdle()
        assertEquals(HouseholdListStatus.LIST_MAX, c.state.value.view.done.size)
        c.clearDone(); advanceUntilIdle()
        assertTrue(c.state.value.view.done.isEmpty() && fa.items.isEmpty())
        val cleared = fa.posts.flatMap { p -> p.getJSONArray("actions").let { a -> (0 until a.length()).map(a::getJSONObject) } }
            .filter { it.getString("op") == "clear_done" }.map { it.getJSONArray("ids").length() }
        assertEquals("a Portal takes at most 600 at once", listOf(300, 300), cleared)
        fa.reachable = false
        c.undo(); advanceUntilIdle()
        assertEquals("all are back at once, before any Portal answers", HouseholdListStatus.LIST_MAX, c.state.value.view.done.size)
        assertEquals(HouseholdListStatus.LIST_MAX, HouseholdListQueue.decode(HouseholdListQueue.encode(store.queue)).size)
        fa.reachable = true
        c.sync(); advanceUntilIdle()
        assertEquals(HouseholdListStatus.LIST_MAX, fa.items.size)
    }

    @Test fun aPortalThatGoesAwayInTheMiddleIsNotCalledAllPortals() = runTest {
        store.queue = (1..60).map { PendingAction("w$it", ListOp.ADD, it.toLong(), HouseholdListIds.itemId("Thing $it"), "Thing $it", null, emptyList()) }
        fa.goesAwayAfter = 1; la.reachable = false
        val c = controller(); c.start(); advanceUntilIdle()
        assertNull(c.state.value.snack)
        assertEquals("fifty are there, ten still wait", 60, c.state.value.view.open.size)
        assertEquals(10, store.queue.size)
        assertEquals("Away from home. 10 changes waiting to send.", c.state.value.status.text)
    }

    @Test fun whatWasJustTypedIsSavedAlthoughThePageGoesAway() = runTest {
        fa.reachable = false; la.reachable = false
        val owner = CoroutineScope(StandardTestDispatcher(testScheduler) + Job())
        val c = HouseholdListController(scope = owner, portals = { listOf(fa, la) }, store = store, device = { "Phone" }, clock = { 1_000L + seq },
            network = { network }, newAid = { "a${++seq}" }, dispatcher = StandardTestDispatcher(testScheduler))
        c.start(); advanceUntilIdle()
        c.add("Milk")
        owner.cancel()
        advanceUntilIdle()
        assertEquals(listOf("Milk"), store.queue.mapNotNull { it.text })
    }

    @Test fun aTickThatIsRejectedIsNotTurnedBackWithoutAWord() = runTest {
        val c = controller(); c.start(); advanceUntilIdle()
        c.add("Eggs"); advanceUntilIdle()
        fa.rejectWith = 400; la.rejectWith = 400
        c.toggle(HouseholdListIds.itemId("Eggs")); advanceUntilIdle()
        assertEquals("1 change couldn’t be saved on the Portals. Try again.", c.state.value.snack!!.text)
        assertEquals(listOf("Eggs"), c.state.value.view.open.map { it.text })
        la.rejectWith = null
        c.toggle(HouseholdListIds.itemId("Eggs")); advanceUntilIdle()
        assertEquals("one Portal took it", "Ticked Eggs.", c.state.value.snack!!.text)
    }

    @Test fun duplicateAddIsCaughtLocally() = runTest {
        val c = controller(); c.start(); advanceUntilIdle()
        c.add("Eggs"); advanceUntilIdle()
        val posts = fa.posts.size
        c.add(" eggs "); advanceUntilIdle()
        assertEquals("Eggs is already on the list.", c.state.value.snack!!.text)
        assertEquals(posts, fa.posts.size)
    }

    @Test fun blankAddAsksForText() = runTest {
        val c = controller(); c.start(); advanceUntilIdle()
        c.add("   ")
        assertEquals("Type something to add first.", c.state.value.snack!!.text)
    }

    @Test fun undoOfAQueuedActionCancelsItInsteadOfSendingTwo() = runTest {
        fa.reachable = false; la.reachable = false; network = NetworkKind.NONE
        val c = controller(); c.start(); advanceUntilIdle()
        c.add("Milk"); advanceUntilIdle()
        c.undo(); advanceUntilIdle()
        assertTrue(store.queue.isEmpty())
        assertTrue(c.state.value.view.open.isEmpty())
        assertEquals("No connection", c.state.value.status.text)
    }

    @Test fun clearDoneThenUndoRestoresEachItem() = runTest {
        val c = controller(); c.start(); advanceUntilIdle()
        c.add("Milk"); advanceUntilIdle()
        val id = HouseholdListIds.itemId("Milk")
        c.toggle(id); advanceUntilIdle()
        c.clearDone(); advanceUntilIdle()
        assertEquals("Cleared 1 done item.", c.state.value.snack!!.text)
        c.undo(); advanceUntilIdle()
        val ops = fa.posts.flatMap { p -> (0 until p.getJSONArray("actions").length()).map { p.getJSONArray("actions").getJSONObject(it).getString("op") } }
        assertEquals(listOf("add", "tick", "clear_done", "restore"), ops)
    }

    @Test fun moveToTopSendsAnOrderAboveTheFirstItem() = runTest {
        val c = controller(); c.start(); advanceUntilIdle()
        c.add("Milk"); advanceUntilIdle(); c.add("Bread"); advanceUntilIdle()
        c.moveToTop(HouseholdListIds.itemId("Milk")); advanceUntilIdle()
        val move = fa.posts.last().getJSONArray("actions").getJSONObject(0)
        assertEquals("move", move.getString("op"))
        assertTrue(move.getDouble("order") < 0.0)
    }

    @Test fun persistedQueueSurvivesARestartAndFlushesOnStart() = runTest {
        store.queue = listOf(PendingAction("old1", ListOp.ADD, 5, HouseholdListIds.itemId("Tea"), "Tea", null, emptyList()))
        val c = controller(); c.start(); advanceUntilIdle()
        assertTrue(store.queue.isEmpty())
        assertEquals("Tea", fa.posts.single().getJSONArray("actions").getJSONObject(0).getString("text"))
        assertEquals("Sent 1 change to both Portals.", c.state.value.snack!!.text)
        c.consumeSnack()
        assertNull(c.state.value.snack)
    }
}
