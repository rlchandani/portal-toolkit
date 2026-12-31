/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.portalinstaller.ui.house

import java.time.LocalDateTime
import java.time.ZoneId
import java.util.Locale
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

class HouseTimeTest {
    private val language = Locale.getDefault()

    @Before fun english() { Locale.setDefault(Locale.US) }
    @After fun back() { Locale.setDefault(language) }

    private fun at(day: Int, hour: Int, minute: Int) =
        LocalDateTime.of(2026, 11, day, hour, minute).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()

    @Test fun theClockFollowsThePhone() {
        assertEquals("7:25 pm", HouseTime.clock(at(19, 19, 25), use24 = false))
        assertEquals("19:25", HouseTime.clock(at(19, 19, 25), use24 = true))
        assertEquals("0:05", HouseTime.clock(at(19, 0, 5), use24 = true))
    }

    @Test fun onlyTodayShowsAClock() {
        val now = at(19, 20, 0)
        assertEquals("since 7:25 pm", HouseTime.since(at(19, 19, 25), use24 = false, now = now))
        assertEquals("since 19:25", HouseTime.since(at(19, 19, 25), use24 = true, now = now))
        assertEquals("since Tue", HouseTime.since(at(17, 19, 25), use24 = true, now = now))
        assertEquals("since 3 Nov", HouseTime.since(at(3, 19, 25), use24 = true, now = now))
        assertNull(HouseTime.since(0, use24 = true, now = now))
    }
}
