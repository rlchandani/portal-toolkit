/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.portalinstaller.data

import java.util.Locale

/** A time of day as shown on the phone. Never for what is saved or sent: that keeps its own format. */
object ClockTime {
    private const val HOUR = 60
    private const val NOON = 12 * HOUR
    private const val DAY = 24 * HOUR

    /** "7:15 AM" / "7:30 PM", or "7:15" / "19:30" on a phone set to 24 hours. */
    fun text(minuteOfDay: Int, use24: Boolean): String {
        val min = Math.floorMod(minuteOfDay, DAY)
        if (use24) return "%d:%02d".format(Locale.ROOT, min / HOUR, min % HOUR)
        return "%d:%02d %s".format(Locale.ROOT, (min / HOUR + 11) % 12 + 1, min % HOUR, if (min < NOON) "AM" else "PM")
    }
}
