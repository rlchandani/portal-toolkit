/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.portalinstaller.ui.common

import org.junit.Assert.assertEquals
import org.junit.Test

class HoldCountsTest {
    private val calls = mutableListOf<Pair<String, Boolean>>()
    private val holds = HoldCounts<String> { key, on -> calls += key to on }

    @Test fun theLastOneToLeaveLetsTheScreenSleep() {
        holds.hold("window")
        holds.hold("window") // the next page is already there while the old one fades out
        holds.release("window")
        assertEquals("still one camera on screen", listOf("window" to true), calls)
        holds.release("window")
        assertEquals(listOf("window" to true, "window" to false), calls)
    }

    @Test fun aDialogsWindowIsCountedByItself() {
        holds.hold("page")
        holds.hold("dialog")
        holds.release("dialog")
        assertEquals(listOf("page" to true, "dialog" to true, "dialog" to false), calls)
    }

    @Test fun holdingAgainAfterSleepWorksAndAnExtraReleaseDoesNothing() {
        holds.release("window")
        assertEquals(emptyList<Pair<String, Boolean>>(), calls)
        repeat(2) { holds.hold("window"); holds.release("window") }
        assertEquals(listOf(true, false, true, false), calls.map { it.second })
    }
}
