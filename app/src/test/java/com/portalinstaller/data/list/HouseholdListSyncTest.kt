/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.portalinstaller.data.list

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HouseholdListSyncTest {
    private val milk = PendingAction("a1", ListOp.ADD, 5, HouseholdListIds.itemId("Milk"), "Milk", null, emptyList())

    @Test fun postsTheQueueToEveryReachablePortalAndAcksOnAnySuccess() = runTest {
        val fa = FakeListPortal("Family Area"); val la = FakeListPortal("Living Area", reachable = false)
        val out = HouseholdListSync.run(listOf(fa, la), listOf(milk), "Rohit’s Pixel", "000000000abc")
        assertEquals(setOf("a1"), out.acked)
        assertEquals(listOf("Family Area"), out.reached)
        assertEquals(listOf("Living Area"), out.unreached)
        assertEquals("Rohit’s Pixel", fa.posts.single().getString("device"))
        assertEquals("000000000abc", fa.posts.single().getString("expectedRevision"))
        assertEquals("Milk", out.snapshot!!.items.single().text)
    }

    @Test fun keepsTheQueueWhenNoPortalAnswers() = runTest {
        val out = HouseholdListSync.run(listOf(FakeListPortal("Family Area", reachable = false)), listOf(milk), "P", null)
        assertTrue(out.acked.isEmpty())
        assertNull(out.snapshot)
        assertEquals(listOf("Family Area"), out.unreached)
    }

    @Test fun anEndedPairingKeepsTheQueueAndIsNotCalledUnreached() = runTest {
        val fa = FakeListPortal("Family Area").apply { ended = true }; val la = FakeListPortal("Living Area", reachable = false)
        for (queue in listOf(listOf(milk), emptyList())) {
            val out = HouseholdListSync.run(listOf(fa, la), queue, "P", null)
            assertEquals(listOf("Family Area"), out.ended.map { it.name })
            assertEquals(listOf("Living Area"), out.unreached)
            assertTrue(out.acked.isEmpty() && out.dropped.isEmpty())
        }
    }

    @Test fun anEmptyQueueOnlyReads() = runTest {
        val fa = FakeListPortal("Family Area")
        val out = HouseholdListSync.run(listOf(fa), emptyList(), "P", null)
        assertTrue(fa.posts.isEmpty())
        assertNotNull(out.snapshot)
        assertEquals(listOf("Family Area"), out.reached)
    }

    @Test fun aRejectedBatchIsDroppedSoItCannotWedgeTheQueue() = runTest {
        val fa = FakeListPortal("Family Area").apply { rejectWith = 400 }
        val out = HouseholdListSync.run(listOf(fa), listOf(milk), "P", null)
        assertEquals(setOf("a1"), out.dropped)
        assertEquals(listOf("Family Area"), out.reached)
    }

    @Test fun anAddThatNoPortalTookIsReportedAndLeavesTheQueue() = runTest {
        val fa = FakeListPortal("Family Area").apply { refuseAdds = "full" }; val la = FakeListPortal("Living Area").apply { refuseAdds = "invalid" }
        val out = HouseholdListSync.run(listOf(fa, la), listOf(milk), "P", null)
        assertEquals("the clearer answer counts", mapOf("a1" to ActionStatus.FULL), out.refused)
        assertEquals(setOf("a1"), out.acked)
        assertEquals(mapOf("a1" to ActionStatus.INVALID), HouseholdListSync.run(listOf(la), listOf(milk), "P", null).refused)
    }

    @Test fun anAddThatOnePortalTookIsNotRefused() = runTest {
        val full = FakeListPortal("Family Area").apply { refuseAdds = "full" }
        for (order in listOf(listOf(full, FakeListPortal("Living Area")), listOf(FakeListPortal("Living Area"), full))) {
            val out = HouseholdListSync.run(order, listOf(milk), "P", null)
            assertTrue(out.refused.isEmpty())
            assertEquals("the list that has it is shown", listOf("Milk"), out.snapshot!!.items.map { it.text })
        }
    }

    @Test fun whatAPortalTookBeforeItWentAwayIsOnTheListThatIsShown() = runTest {
        val fa = FakeListPortal("Family Area").apply { goesAwayAfter = 1 }
        val many = (1..60).map { PendingAction("a$it", ListOp.ADD, it.toLong(), HouseholdListIds.itemId("Thing $it"), "Thing $it", null, emptyList()) }
        val out = HouseholdListSync.run(listOf(fa), many, "P", null)
        assertEquals(50, out.acked.size)
        assertEquals(50, out.snapshot!!.items.size)
        assertEquals(listOf("Family Area"), out.unreached)
    }

    private fun things(n: Int) = (1..n).map { PendingAction("a$it", ListOp.ADD, it.toLong(), HouseholdListIds.itemId("Thing $it"), "Thing $it", null, emptyList()) }

    @Test fun theListThatHasTheMostOfWhatWasSentIsShown() = runTest {
        fun half(name: String, parts: Int) = FakeListPortal(name).apply { goesAwayAfter = parts }
        // went away with 50 of 60, the other one is full and took none
        for (turned in listOf(false, true)) {
            val two = listOf(half("A", 1), FakeListPortal("B").apply { refuseAdds = "full" }).let { if (turned) it.reversed() else it }
            val out = HouseholdListSync.run(two, things(60), "P", null)
            assertEquals("turned $turned", 50, out.snapshot!!.items.size)
            assertEquals("the last ten were refused by the only one that answered", (51..60).map { "a$it" }.toSet(), out.refused.keys)
        }
        // both went away, one later
        for (turned in listOf(false, true)) {
            val two = listOf(half("A", 2), half("B", 1)).let { if (turned) it.reversed() else it }
            assertEquals("turned $turned", 100, HouseholdListSync.run(two, things(120), "P", null).snapshot!!.items.size)
        }
        // the other one took everything
        for (turned in listOf(false, true)) {
            val two = listOf(half("A", 1).apply { refuseAdds = "full" }, FakeListPortal("B")).let { if (turned) it.reversed() else it }
            val out = HouseholdListSync.run(two, things(60), "P", null)
            assertEquals("turned $turned", 60, out.snapshot!!.items.size)
            assertTrue(out.refused.isEmpty())
        }
    }

    @Test fun whatAPortalRefusedBeforeItWentAwayIsStillSaid() = runTest {
        val fa = FakeListPortal("Family Area").apply { goesAwayAfter = 1; refuseAdds = "full" }
        val many = (1..60).map { PendingAction("a$it", ListOp.ADD, it.toLong(), HouseholdListIds.itemId("Thing $it"), "Thing $it", null, emptyList()) }
        val out = HouseholdListSync.run(listOf(fa), many, "P", null)
        assertEquals((1..50).map { "a$it" }.toSet(), out.refused.keys)
        assertEquals("the same have left the queue", out.acked, out.refused.keys)
    }

    @Test fun aPortalThatRejectsEverythingDoesNotSayWhatTheListIs() = runTest {
        val no = FakeListPortal("Family Area").apply { rejectWith = 400 }; val yes = FakeListPortal("Living Area")
        val out = HouseholdListSync.run(listOf(no, yes), listOf(milk), "P", null)
        assertEquals(listOf("Milk"), out.snapshot!!.items.map { it.text })
        assertTrue(out.refused.isEmpty())
        assertEquals("said, not silent", mapOf("a1" to ActionStatus.INVALID), HouseholdListSync.run(listOf(no), listOf(milk), "P", null).refused)
    }

    @Test fun sendsLongQueuesInChunks() = runTest {
        val fa = FakeListPortal("Family Area")
        val many = (1..60).map { PendingAction("a$it", ListOp.TICK, it.toLong(), "h1", null, null, emptyList()) }
        val out = HouseholdListSync.run(listOf(fa), many, "P", null)
        assertEquals(listOf(50, 10), fa.posts.map { it.getJSONArray("actions").length() })
        assertEquals(60, out.acked.size)
    }

    @Test fun noPairedPortalsMeansNothingReached() = runTest {
        val out = HouseholdListSync.run(emptyList(), listOf(milk), "P", null)
        assertTrue(out.reached.isEmpty() && out.unreached.isEmpty() && out.acked.isEmpty())
    }
}
