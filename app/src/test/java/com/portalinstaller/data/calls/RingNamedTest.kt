/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.portalinstaller.data.calls

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** An answer or a decline counts for the ring it was given to, and for no other. */
class RingNamedTest {
    private fun PhoneCallState.after(event: PhoneCallEvent) = PhoneCallMachine.reduce(this, event).state

    private fun ring(id: String) = PhoneCallEvent.FromPortal("s1", "p1", PortalMessage.Ring(id, video = true, name = "Kitchen"), NOW)

    @Test fun onlyTheCallThatRingsNow() {
        val state = PhoneCallState().after(ring("first"))
        assertTrue(state.rings("first"))
        assertFalse(state.rings("second"))
        assertFalse(state.rings(""))
        assertFalse(PhoneCallState().rings("first"))
    }

    @Test fun anAnswerCountsOnce() =
        assertFalse(PhoneCallState().after(ring("first")).after(PhoneCallEvent.Answer(audioOnly = false, NOW)).rings("first"))

    @Test fun afterItsEndTheNextRingIsNotMeant() {
        val ended = PhoneCallState().after(ring("first")).after(PhoneCallEvent.Decline(NOW))
        assertFalse(ended.rings("first"))
        val next = ended.after(ring("second"))
        assertFalse(next.rings("first"))
        assertTrue(next.rings("second"))
    }

    @Test fun aCallThisPhonePlacedCanNotBeAnsweredHere() =
        assertFalse(PhoneCallState().after(PhoneCallEvent.Dial("out", PortalRef("s1", "p1", "Kitchen"), true, NOW)).rings("out"))

    private companion object { const val NOW = 1_000L }
}
