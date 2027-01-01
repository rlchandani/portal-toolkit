/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.portalinstaller.ui.controlcenter

import com.portalinstaller.data.companion.CompanionDevice
import com.portalinstaller.data.companion.DiscoveredPortal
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

    @Test fun theAddressIsExplained() {
        val at = "http://192.168.1.30:8723"
        assertEquals("Looking for Kitchen…", PairAgain.addressHint("Kitchen", looking = true, proven = null, address = ""))
        assertEquals("Kitchen proved that it is at this address.", PairAgain.addressHint("Kitchen", false, at, at))
        for ((proven, typed) in listOf(null to "", null to at, at to "http://192.168.1.66:8723"))
            assertTrue(PairAgain.addressHint("Kitchen", false, proven, typed).startsWith("Enter the address that Kitchen shows"))
    }

    @Test fun namesFromTheNetworkAreOneShortVisibleLine() {
        assertEquals("Kitchen", OfferedPortal.cleanName("Kitchen"))
        assertEquals("Mom's room (2)", OfferedPortal.cleanName("  Mom's \n room\t(2) "))
        assertEquals("bidi and zero width", "Kit chen", OfferedPortal.cleanName("\u202EKit\u202C\u2066\u200B\u2069chen\uFEFF"))
        assertEquals("Küche", OfferedPortal.cleanName("Küche"))
        assertEquals("St. John room", OfferedPortal.cleanName("St. John room"))
        val long = OfferedPortal.cleanName("Kitchen ".repeat(30))!!
        assertTrue(long.length <= 40 && long.endsWith("…"))
        for (nothing in listOf("", "   ", "\u200B\n\u202E")) assertEquals(null, OfferedPortal.cleanName(nothing))
    }

    @Test fun aNameThatLooksLikeAnAddressIsNotOffered() {
        for (name in listOf("192.168.1.20", "Kitchen 192.168.1.20:8723", "Kitchen · 10.0.0.5", "192\u200B.168.1.20", "１９２．１６８．１．２０", "192 . 168 . 1 . 20",
            "portal:8723", "Kitchen :8723", "http://kitchen", "kitchen.local", "fe80::1", "192.168.1"))
            assertEquals(name, null, OfferedPortal.cleanName(name))
        val found = listOf(DiscoveredPortal("Kitchen · 192.168.1.20", "http://192.168.1.66:8723"), DiscoveredPortal("Kitchen", "http://192.168.1.20:8723"))
        assertEquals(listOf(OfferedPortal("192.168.1.20:8723", "Kitchen", "http://192.168.1.20:8723")), OfferedPortal.of(found))
        assertEquals("false names don't use up the five places", 5,
            OfferedPortal.of(List(20) { DiscoveredPortal("10.0.0.$it", "http://10.0.0.$it:8723") } + List(7) { DiscoveredPortal("Room $it", "http://10.0.1.$it:8723") }).size)
    }

    @Test fun theTextNamesTheReasonAndTheWay() {
        assertEquals("Pair Kitchen again", PairAgain.title("Kitchen"))
        assertTrue(PairAgain.text(PortalTrouble.PAIRING_ENDED).startsWith("This phone's pairing ended."))
        assertTrue(PairAgain.text(PortalTrouble.KEY_DIFFERS).contains("household key"))
        for (t in listOf(PortalTrouble.PAIRING_ENDED, PortalTrouble.KEY_DIFFERS)) assertTrue(PairAgain.text(t).contains("Show pairing code"))
    }
}
