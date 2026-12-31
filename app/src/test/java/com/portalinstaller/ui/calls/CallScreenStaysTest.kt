/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.portalinstaller.ui.calls

import com.portalinstaller.data.calls.PhoneCallEvent
import com.portalinstaller.data.calls.PhoneCallMachine
import com.portalinstaller.data.calls.PhoneCallState
import com.portalinstaller.data.calls.PhoneCallTimings
import com.portalinstaller.data.calls.PortalMessage
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** How long the call page has something to show; it closes itself after that. */
class CallScreenStaysTest {
    private fun PhoneCallState.after(event: PhoneCallEvent) = PhoneCallMachine.reduce(this, event).state

    private fun ring(id: String, now: Long) = PhoneCallEvent.FromPortal("s1", "p1", PortalMessage.Ring(id, video = false, name = "Kitchen"), now)

    @Test fun withoutACallThereIsNothingToShow() = assertFalse(PhoneCallState().hasScreen)

    @Test fun itStaysForTheRingAndTheEndCardAndNotLonger() {
        val ringing = PhoneCallState().after(ring("c1", START))
        assertTrue(ringing.hasScreen)
        val ended = ringing.after(PhoneCallEvent.Decline(START))
        assertTrue(ended.hasScreen)
        assertTrue(ended.after(PhoneCallEvent.Tick(START + PhoneCallTimings.ENDED_SHOW_MS - 1)).hasScreen)
        assertFalse(ended.after(PhoneCallEvent.Tick(START + PhoneCallTimings.ENDED_SHOW_MS)).hasScreen)
        assertFalse(ended.after(PhoneCallEvent.DismissEnded).hasScreen)
    }

    @Test fun aRingDuringTheEndCardKeepsIt() {
        val again = PhoneCallState().after(ring("c1", START)).after(PhoneCallEvent.Decline(START)).after(ring("c2", START + 1))
        assertTrue(again.after(PhoneCallEvent.Tick(START + PhoneCallTimings.ENDED_SHOW_MS)).hasScreen)
    }

    private companion object { const val START = 1_000L }
}
