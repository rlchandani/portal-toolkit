/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.portalinstaller.data.calls

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The poll loop against a fake clock: how many requests, and how soon a ring is picked up. */
@OptIn(ExperimentalCoroutinesApi::class)
class CallPollLoopTest {
    private val idle = PhoneCallTimings.POLL_IDLE_MS
    private val page = PhoneCallTimings.POLL_CALLS_PAGE_MS

    /** One Portal: when it was asked, how long it takes to answer, whether it answers. */
    private class Portal(val takesMs: Long = 0, val answers: Boolean = true) {
        val asked = mutableListOf<Long>()
        var finished = 0
    }

    private fun TestScope.poll(portal: Portal, pace: MutableStateFlow<Long?>, scope: CoroutineScope = backgroundScope,
                               paired: () -> Boolean = { true }): Job = scope.launch {
        CallPollLoop.run(pace, { currentTime }, paired) {
            portal.asked += currentTime
            delay(portal.takesMs)
            portal.finished++
            portal.answers
        }
    }

    @Test fun requestsPerMinuteForOnePortal() = runTest {
        val quiet = Portal(takesMs = 40)
        val calls = Portal(takesMs = 40)
        poll(quiet, MutableStateFlow(idle))
        poll(calls, MutableStateFlow(page))
        advanceTimeBy(60_000)
        assertEquals("any other page", 30, quiet.asked.size)
        assertEquals("the Calls page", 40, calls.asked.size)
    }

    @Test fun aSlowAnswerDoesNotPushTheNextRequestBack() = runTest {
        val slow = Portal(takesMs = 900)
        poll(slow, MutableStateFlow(idle))
        advanceTimeBy(6_001)
        assertEquals(listOf(0L, 2_000L, 4_000L, 6_000L), slow.asked)
    }

    @Test fun aRingIsPickedUpInsideThePortalsFourSecondsAlsoOnSlowWifi() = runTest {
        val portal = Portal(takesMs = 900)
        poll(portal, MutableStateFlow(idle))
        advanceTimeBy(60_000)
        val longest = portal.asked.zipWithNext { a, b -> b - a }.max()
        // Ring just missed one request; the next one brings it, and our reply takes as long again.
        assertTrue("longest gap $longest", longest + 2 * portal.takesMs < 4_000)
    }

    @Test fun aPortalThatIsOffDoesNotHoldUpTheOthers() = runTest {
        val off = Portal(takesMs = 3_000, answers = false)
        val kitchen = Portal(takesMs = 40)
        val pace = MutableStateFlow<Long?>(idle)
        poll(off, pace)
        poll(kitchen, pace)
        advanceTimeBy(8_001)
        assertEquals(listOf(0L, 2_000L, 4_000L, 6_000L, 8_000L), kitchen.asked)
        assertEquals("a longer rest from the second failure on", listOf(0L, 3_250L, 7_750L), off.asked)
    }

    @Test fun oneLostRequestIsMadeUpForAtOnce() = runTest {
        val asked = mutableListOf<Long>()
        backgroundScope.launch {
            CallPollLoop.run(MutableStateFlow(idle), { currentTime }) {
                asked += currentTime
                val lost = asked.size == 2 || asked.size == 4 // each one alone, with an answer in between
                if (lost) delay(CallClient.POLL_TIMEOUT_MS)
                !lost
            }
        }
        advanceTimeBy(13_000)
        assertEquals(listOf(0L, 2_000L, 6_250L, 8_250L, 12_500L), asked)
    }

    @Test fun openingTheCallsPageCountsAtOnceInTheMiddleOfAWait() = runTest {
        val portal = Portal()
        val pace = MutableStateFlow<Long?>(idle)
        poll(portal, pace)
        advanceTimeBy(1_000)
        pace.value = page
        advanceTimeBy(501)
        assertEquals(listOf(0L, 1_500L), portal.asked)
        pace.value = idle
        advanceTimeBy(1_600) // the slow turn would be due at 3,500
        assertEquals("back to the slow pace", 2, portal.asked.size)
    }

    @Test fun aRingMidWaitGoesToTheCallPaceWithoutDelay() = runTest {
        val portal = Portal()
        val pace = MutableStateFlow<Long?>(idle)
        poll(portal, pace)
        advanceTimeBy(1_500)
        pace.value = PhoneCallTimings.POLL_IN_CALL_MS
        runCurrent()
        assertEquals(listOf(0L, 1_500L), portal.asked)
    }

    @Test fun closingTheAppEndsTheLoopButNeverCutsARequestOff() = runTest {
        val portal = Portal(takesMs = 500)
        val pace = MutableStateFlow<Long?>(idle)
        val job = poll(portal, pace)
        advanceTimeBy(100)
        pace.value = null
        runCurrent()
        assertTrue("its answer may carry a ring", job.isActive)
        advanceTimeBy(500)
        assertEquals(1, portal.finished)
        assertFalse(job.isActive)
        advanceTimeBy(10_000)
        assertEquals(1, portal.asked.size)
    }

    @Test fun closingTheAppDuringAWaitEndsTheLoopAtOnce() = runTest {
        val portal = Portal()
        val pace = MutableStateFlow<Long?>(idle)
        val job = poll(portal, pace)
        advanceTimeBy(100)
        pace.value = null
        runCurrent()
        assertFalse(job.isActive)
    }

    @Test fun aForgottenPortalIsNotAskedAgain() = runTest {
        val portal = Portal()
        var paired = true
        val job = poll(portal, MutableStateFlow(idle), paired = { paired })
        runCurrent()
        paired = false
        advanceTimeBy(10_000)
        assertEquals(1, portal.asked.size)
        assertFalse(job.isActive)
    }
}
