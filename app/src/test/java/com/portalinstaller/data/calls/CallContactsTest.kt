/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.portalinstaller.data.calls

import com.portalinstaller.data.companion.PortalTrouble
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CallContactsTest {
    private val t = 5_000_000L
    private fun info(inCall: Boolean = false, quiet: Boolean = false, phones: Boolean = true) =
        PortalInfo("p1", "Kitchen", inCall, quiet, phones)

    @Test fun syncFollowsPairingsAndKeepsKnowledge() {
        val polled = CallContacts.polled(CallContacts.sync(emptyList(), listOf("s1" to "Kitchen Portal")), "s1", info(), t)
        val again = CallContacts.sync(polled, listOf("s1" to "Kitchen (renamed)", "s2" to "Den"))
        assertEquals(listOf("s1", "s2"), again.map { it.sessionId })
        assertEquals("Kitchen", again[0].name) // the Portal's own room name wins once heard
        assertEquals("Den", again[1].name)
        assertEquals("p1", CallContacts.portalId(again, "s1"))
        assertNull(CallContacts.portalId(again, "s2"))
        assertTrue(CallContacts.sync(again, emptyList()).isEmpty())
    }

    @Test fun aFailedPollSaysWhyInsteadOfCheckingForEver() {
        val list = CallContacts.sync(emptyList(), listOf("s1" to "Kitchen", "s2" to "Den"))
        fun after(l: List<CallContact>, trouble: PortalTrouble?) = CallContacts.failed(l, "s1", trouble)
        fun shown(l: List<CallContact>, at: Long = t) = CallContacts.presence(l.first(), at)
        assertEquals(ContactPresence.OFFLINE, shown(after(list, PortalTrouble.AWAY)))
        assertEquals(ContactPresence.KEY_DIFFERS, shown(after(list, PortalTrouble.KEY_DIFFERS)))
        assertEquals(ContactPresence.NEEDS_UPDATE, shown(after(list, PortalTrouble.NEEDS_UPDATE)))
        assertEquals(ContactPresence.CHECKING, CallContacts.presence(after(list, PortalTrouble.AWAY)[1], t))
        val live = CallContacts.polled(list, "s1", info(), t)
        assertEquals("one missed poll is not offline", ContactPresence.AVAILABLE, shown(after(live, PortalTrouble.AWAY), t + 1))
        val ended = after(live, PortalTrouble.PAIRING_ENDED)
        assertEquals("at once, not after six seconds", ContactPresence.PAIRING_ENDED, shown(ended, t + 1))
        assertEquals("still true when it goes away", ContactPresence.PAIRING_ENDED, shown(after(ended, PortalTrouble.AWAY), t + 1))
        val repaired = after(after(list, PortalTrouble.KEY_DIFFERS), null)
        assertEquals("the key was put right, calls still fail", ContactPresence.OFFLINE, shown(repaired))
        assertEquals("paired again", ContactPresence.AVAILABLE, shown(CallContacts.polled(ended, "s1", info(), t)))
    }

    @Test fun aMessageNeedsAPortalThatAnswers() {
        assertEquals(setOf(ContactPresence.AVAILABLE, ContactPresence.IN_CALL, ContactPresence.QUIET, ContactPresence.PHONES_OFF),
            ContactPresence.entries.filter { it.answers }.toSet())
    }

    @Test fun presence() {
        val c = CallContact("s1", "K")
        assertEquals(ContactPresence.CHECKING, CallContacts.presence(c, t))
        assertNull(c.ref())
        fun p(i: PortalInfo, at: Long = t) = CallContacts.presence(c.copy(portal = i, lastOkMs = t), at)
        assertEquals(ContactPresence.AVAILABLE, p(info()))
        assertEquals(ContactPresence.IN_CALL, p(info(inCall = true)))
        assertEquals(ContactPresence.QUIET, p(info(quiet = true)))
        assertEquals(ContactPresence.PHONES_OFF, p(info(phones = false, inCall = true)))
        assertEquals(ContactPresence.OFFLINE, p(info(), t + PhoneCallTimings.OFFLINE_AFTER_MS + 1))
        assertTrue(ContactPresence.AVAILABLE.callable)
        assertTrue(ContactPresence.entries.filter { it.callable } == listOf(ContactPresence.AVAILABLE))
        assertEquals(PortalRef("s1", "p1", "Kitchen"), c.copy(portal = info()).ref())
        assertEquals(ContactPresence.CHECKING, CallContacts.presence(c.copy(lastOkMs = t), t))
    }
}
