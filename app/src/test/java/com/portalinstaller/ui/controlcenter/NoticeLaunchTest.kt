/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.portalinstaller.ui.controlcenter

import android.content.Intent
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`

/** A tapped notice opens its page, and only pages on the list can be asked for. */
class NoticeLaunchTest {
    @After fun nothingWaits() { NoticeLaunch.pending.value?.let(NoticeLaunch::consume) }

    private fun tapped(page: String?, flags: Int = 0): Intent = mock(Intent::class.java).also {
        `when`(it.getStringExtra(NoticeLaunch.EXTRA_PAGE)).thenReturn(page)
        `when`(it.flags).thenReturn(flags)
    }

    @Test fun everyNoticeHasItsPage() {
        assertEquals(NoticePlace(CenterTab.HOME, CenterDetail.TIMERS), NoticePage.TIMERS.place)
        assertEquals(NoticePlace(CenterTab.HOME, CenterDetail.CALLS), NoticePage.CALLS.place)
        assertEquals(NoticePlace(CenterTab.HOUSE, cameras = true), NoticePage.DOORBELL.place)
        assertEquals(NoticePlace(CenterTab.HOME), NoticePage.UPDATE.place)
    }

    @Test fun eachPageIsFoundByItsOwnName() {
        NoticePage.entries.forEach { assertEquals(it, NoticePage.of(it.wire)) }
        assertEquals(NoticePage.entries.size, NoticePage.entries.map { it.wire }.toSet().size)
    }

    @Test fun aNameThatIsNotOnTheListOpensNothing() {
        listOf(null, "", " timers", "TIMERS", "settings", "snapshots", "timers/../calls", "x".repeat(10_000)).forEach {
            assertNull(NoticePage.of(it))
            NoticeLaunch.accept(tapped(it))
            assertNull(NoticeLaunch.pending.value)
        }
        NoticeLaunch.accept(null)
        assertNull(NoticeLaunch.pending.value)
    }

    @Test fun aTapWaitsUntilThePageIsOpenedAndThenIsGone() {
        val intent = tapped("timers")
        NoticeLaunch.accept(intent)
        assertEquals(NoticePage.TIMERS, NoticeLaunch.pending.value)
        verify(intent).removeExtra(NoticeLaunch.EXTRA_PAGE)
        NoticeLaunch.consume(NoticePage.TIMERS)
        assertNull(NoticeLaunch.pending.value)
    }

    @Test fun aNewerTapIsNotLostWhenTheOlderOneIsDone() {
        NoticeLaunch.accept(tapped("timers"))
        NoticeLaunch.accept(tapped("calls"))
        NoticeLaunch.consume(NoticePage.TIMERS)
        assertEquals(NoticePage.CALLS, NoticeLaunch.pending.value)
    }

    @Test fun openingTheAppAgainFromTheRecentAppsIsNotATap() {
        NoticeLaunch.accept(tapped("timers", Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY or Intent.FLAG_ACTIVITY_NEW_TASK))
        assertNull(NoticeLaunch.pending.value)
    }

    @Test fun theOpenAppIsReusedInsteadOfASecondCopy() {
        listOf(Intent.FLAG_ACTIVITY_NEW_TASK, Intent.FLAG_ACTIVITY_CLEAR_TOP, Intent.FLAG_ACTIVITY_SINGLE_TOP).forEach {
            assertTrue(NoticeLaunch.REUSE_OPEN_APP and it != 0)
        }
    }
}
