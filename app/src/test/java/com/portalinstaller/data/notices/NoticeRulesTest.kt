/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.portalinstaller.data.notices

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NoticeRulesTest {
    @Test fun asksOnceAfterTheFirstPairing() {
        fun ask(sdk: Int = 34, connected: Boolean = true, allowed: Boolean = false, asked: Boolean = false) =
            NoticeRules.shouldAsk(sdk, connected, allowed, asked)
        assertTrue(ask())
        assertFalse("nothing to tell before a Portal is paired", ask(connected = false))
        assertFalse(ask(allowed = true))
        assertFalse("a no is a no", ask(asked = true))
        assertFalse("older Android has no question", ask(sdk = 32))
        assertTrue(ask(sdk = 33))
    }

    /** A page that asks by itself would ask again after a no: the wiring has no JVM seam, so this reads the source. */
    @Test fun everyPageAsksThroughTheOneQuestion() {
        val sources = File("src/main/java")
        assertTrue("run from the app module", sources.isDirectory)
        val asks = Regex("""launch\(\s*(Manifest\.permission\.)?POST_NOTIFICATIONS""")
        assertEquals(listOf("PhoneNoticesViews.kt"),
            sources.walkTopDown().filter { it.extension == "kt" && asks.containsMatchIn(it.readText()) }.map { it.name }.toList())
    }

    private var remembered = 40
    private var shown = 0
    private fun announce(code: Int, works: Boolean) =
        NoticeRules.announceOnce(code, remembered, show = { shown++; works }, remember = { remembered = it })

    @Test fun anUpdateIsRememberedOnlyWhenItsNoticeWasShown() {
        announce(45, works = false)
        assertEquals(40, remembered)
        announce(45, works = true)
        assertEquals(45, remembered)
        assertEquals("tried again after the one that didn't show", 2, shown)
    }

    @Test fun aShownUpdateIsNotAnnouncedAgain() {
        remembered = 45
        announce(45, works = true)
        announce(44, works = true)
        assertEquals(0, shown)
        announce(46, works = true)
        assertEquals(1, shown)
        assertEquals(46, remembered)
    }
}
