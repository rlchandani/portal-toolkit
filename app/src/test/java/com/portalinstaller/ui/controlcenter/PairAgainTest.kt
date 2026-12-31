/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.portalinstaller.ui.controlcenter

import com.portalinstaller.data.companion.CompanionDevice
import com.portalinstaller.data.companion.PortalTrouble
import com.portalinstaller.data.companion.PortalTroubles
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PairAgainTest {
    private val devices = listOf("a", "b", "c").map { CompanionDevice(it, it.uppercase(), "http://$it:8723") }

    @Test fun homeOffersTheOtherPortalsWhosePairingEnded() {
        val troubles = PortalTroubles(ended = setOf("a", "b", "forgotten"), otherKey = setOf("c"))
        assertEquals(listOf("b"), PairAgain.others(devices, "a", troubles).map { it.id })
        assertEquals(listOf("a", "b"), PairAgain.others(devices, null, troubles).map { it.id })
        assertTrue(PairAgain.others(devices, "a", PortalTroubles()).isEmpty())
    }

    @Test fun pairingAgainKeepsThePageAndANewPortalDoesNot() {
        for (page in CenterDetail.entries) {
            assertEquals(page, detailAfterPairing(page, again = true))
            assertEquals(CenterDetail.NONE, detailAfterPairing(page, again = false))
        }
    }

    @Test fun theTextNamesTheReasonAndTheWay() {
        assertEquals("Pair Kitchen again", PairAgain.title("Kitchen"))
        assertTrue(PairAgain.text(PortalTrouble.PAIRING_ENDED).startsWith("This phone's pairing ended."))
        assertTrue(PairAgain.text(PortalTrouble.KEY_DIFFERS).contains("household key"))
        for (t in listOf(PortalTrouble.PAIRING_ENDED, PortalTrouble.KEY_DIFFERS)) assertTrue(PairAgain.text(t).contains("Show pairing code"))
    }
}
