/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.portalinstaller.data

import org.junit.Assert.assertEquals
import org.junit.Test

class ClockTimeTest {
    @Test fun twelveHours() {
        assertEquals("12:00 AM", ClockTime.text(0, use24 = false))
        assertEquals("7:05 AM", ClockTime.text(7 * 60 + 5, use24 = false))
        assertEquals("12:00 PM", ClockTime.text(720, use24 = false))
        assertEquals("11:59 PM", ClockTime.text(1439, use24 = false))
    }

    @Test fun twentyFourHours() {
        assertEquals("0:00", ClockTime.text(0, use24 = true))
        assertEquals("7:05", ClockTime.text(7 * 60 + 5, use24 = true))
        assertEquals("12:00", ClockTime.text(720, use24 = true))
        assertEquals("23:59", ClockTime.text(1439, use24 = true))
    }

    @Test fun midnightAtTheEndOfTheDayIsMidnight() {
        assertEquals("0:00", ClockTime.text(1440, use24 = true))
        assertEquals("12:00 AM", ClockTime.text(1440, use24 = false))
    }
}
