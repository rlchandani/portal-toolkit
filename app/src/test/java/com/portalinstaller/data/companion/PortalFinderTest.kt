/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.portalinstaller.data.companion

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PortalFinderTest {
    private val lan = MovedPortalsLan()
    private val kitchen = lan.Portal("k", "Kitchen", "token-kitchen")
    private val living = lan.Portal("l", "Living Area", "token-living")
    private fun url(host: String) = "http://$host:8723"

    private fun assertNoTokenSent() {
        assertTrue(lan.requests.none { it.sessionToken != null })
        for (token in listOf(kitchen.token, living.token)) assertEquals(emptyList<String>(), lan.sentTokenTo(token))
        assertTrue("no name or id either", lan.requests.none { "itchen" in it.body.orEmpty() || "\"id\"" in it.body.orEmpty() })
    }

    @Test fun aPortalWithANewAddressIsFoundByNameAndProof() = runTest {
        lan.at["192.168.1.30"] = kitchen
        lan.announced += "Kitchen" to "192.168.1.30"
        assertEquals(mapOf("k" to url("192.168.1.30")), lan.finder().find(listOf(lan.saved(kitchen, "192.168.1.20")), emptySet()))
        assertNoTokenSent()
        assertFalse("the network isn't searched for longer than needed", lan.searching)
    }

    @Test fun aPortalThatAnswersAtItsAddressIsNotSearchedFor() = runTest {
        lan.at["192.168.1.20"] = kitchen
        assertEquals(emptyMap<String, String>(), lan.finder().find(listOf(lan.saved(kitchen, "192.168.1.20")), setOf("k")))
        assertEquals(0, lan.searches)
    }

    @Test fun aFalsePortalWithTheRightNameIsNotBelieved() = runTest {
        lan.at["192.168.1.30"] = kitchen
        // It passes every question on to the real one and gives back what that says.
        lan.at["192.168.1.66"] = MovedPortalsLan.Device { request, _, _ -> kitchen.answer(request, "192.168.1.30", 8723) }
        // And one that answers whatever it likes.
        lan.at["192.168.1.67"] = MovedPortalsLan.Device { _, _, _ -> CompanionResponse(200, """{"ok":true,"id":"k","here":"${"0".repeat(64)}"}""") }
        lan.announced += listOf("Kitchen" to "192.168.1.66", "Kitchen (2)" to "192.168.1.67")
        assertEquals(emptyMap<String, String>(), lan.finder().find(listOf(lan.saved(kitchen, "192.168.1.20")), emptySet()))
        assertNoTokenSent()
        lan.announced += "Kitchen (3)" to "192.168.1.30"
        assertEquals(mapOf("k" to url("192.168.1.30")), lan.finder().find(listOf(lan.saved(kitchen, "192.168.1.20")), emptySet()))
    }

    @Test fun ofTwoPortalsWithOneNameEachIsFoundForItself() = runTest {
        val other = lan.Portal("o", "Kitchen", "token-other")
        lan.at["192.168.1.30"] = other
        lan.at["192.168.1.31"] = kitchen
        lan.announced += listOf("Kitchen" to "192.168.1.30", "Kitchen (2)" to "192.168.1.31")
        assertEquals(mapOf("k" to url("192.168.1.31"), "o" to url("192.168.1.30")),
            lan.finder().find(listOf(lan.saved(kitchen, "192.168.1.20"), lan.saved(other, "192.168.1.21")), emptySet()))
    }

    @Test fun twoPortalsThatChangedPlacesAreBothPutRight() = runTest {
        lan.at["192.168.1.20"] = living
        lan.at["192.168.1.21"] = kitchen
        lan.announced += listOf("Kitchen" to "192.168.1.21", "Living Area" to "192.168.1.20")
        assertEquals(mapOf("k" to url("192.168.1.21"), "l" to url("192.168.1.20")),
            lan.finder().find(listOf(lan.saved(kitchen, "192.168.1.20"), lan.saved(living, "192.168.1.21")), emptySet()))
        assertNoTokenSent()
    }

    @Test fun anAddressThatIsAnotherPortalsNowIsGivenUpEvenWhenTheNewOneIsNotFound() = runTest {
        lan.at["192.168.1.20"] = living
        val saved = listOf(lan.saved(kitchen, "192.168.1.20"), lan.saved(living, "192.168.1.20"))
        assertEquals(mapOf("k" to PortalAddress.UNKNOWN), lan.finder().find(saved, emptySet()))
        // Later it is back.
        lan.at["192.168.1.30"] = kitchen
        lan.announced += "Kitchen" to "192.168.1.30"
        val without = listOf(CompanionSession(saved[0].device.copy(endpoint = PortalAddress.UNKNOWN), kitchen.token), saved[1])
        assertEquals(mapOf("k" to url("192.168.1.30")), lan.finder().find(without, emptySet()))
    }

    @Test fun somethingElseAtTheAddressCountsOnlyWhenThePortalCouldNotBeUsed() = runTest {
        lan.at["192.168.1.20"] = MovedPortalsLan.Device { _, _, _ -> CompanionResponse(200, "<html>TV</html>") }
        lan.at["192.168.1.30"] = kitchen
        lan.announced += "Kitchen" to "192.168.1.30"
        val saved = listOf(lan.saved(kitchen, "192.168.1.20"))
        assertEquals(emptyMap<String, String>(), lan.finder().find(saved, emptySet()))
        assertEquals(mapOf("k" to url("192.168.1.30")), lan.finder().find(saved, setOf("k")))
    }

    @Test fun whoIsNotFoundIsNamed() = runTest {
        lan.at["192.168.1.20"] = living
        val saved = listOf(lan.saved(kitchen, "192.168.1.20"), lan.saved(living, "192.168.1.20"))
        assertEquals(PortalFinder.Outcome(mapOf("k" to PortalAddress.UNKNOWN), setOf("k")), lan.finder().search(saved, emptySet()))
        lan.at["192.168.1.30"] = kitchen
        lan.announced += "Kitchen" to "192.168.1.30"
        assertEquals(PortalFinder.Outcome(mapOf("k" to url("192.168.1.30"))), lan.finder().search(saved, emptySet()))
    }

    @Test fun anOlderPortalStaysWhereItIs() = runTest {
        val old = lan.Portal("old", "Hall", "token-old", knowsQuestion = false)
        lan.at["192.168.1.20"] = old
        assertEquals(emptyMap<String, String>(), lan.finder().find(listOf(lan.saved(old, "192.168.1.20")), emptySet()))
        lan.at.clear()
        lan.at["192.168.1.30"] = old
        lan.announced += "Hall" to "192.168.1.30"
        assertEquals("only the PIN helps", emptyMap<String, String>(), lan.finder().find(listOf(lan.saved(old, "192.168.1.20")), emptySet()))
        assertEquals(emptyList<String>(), lan.sentTokenTo(old.token))
    }

    @Test fun othersOnTheNetworkAreNotEvenAsked() = runTest {
        lan.announced += listOf("Kitchen 2" to "192.168.1.40", "Bath" to "192.168.1.41", "Kitchen" to "8.8.8.8")
        lan.finder().find(listOf(lan.saved(kitchen, "192.168.1.20")), emptySet())
        assertEquals(listOf("http://192.168.1.20:8723/remote/whereis"), lan.requests.map { it.url })
    }

    @Test fun aHundredFalseKitchensGetSixteenQuestions() = runTest {
        for (n in 1..100) lan.announced += "Kitchen ($n)" to "192.168.2.$n"
        lan.finder().find(listOf(lan.saved(kitchen, "192.168.1.20")), emptySet())
        assertEquals(1 + 16, lan.requests.size)
    }

    @Test fun beforePairingAgainOnlyAnAddressWithAProofIsGiven() = runTest {
        val saved = lan.saved(kitchen, "192.168.1.20")
        lan.at["192.168.1.20"] = kitchen
        assertEquals(url("192.168.1.20"), lan.finder().provenAddress(saved))
        // A stranger there says that the pairing ended, to get the PIN.
        lan.at["192.168.1.20"] = MovedPortalsLan.Device { _, _, _ -> CompanionResponse(401, """{"ok":false,"error":"unauthorized"}""") }
        assertNull(lan.finder().provenAddress(saved))
        lan.at["192.168.1.30"] = kitchen
        lan.announced += "Kitchen" to "192.168.1.30"
        assertEquals(url("192.168.1.30"), lan.finder().provenAddress(saved))
        // The real one has removed this phone: nobody can prove anything, and the field stays empty.
        lan.at["192.168.1.30"] = lan.Portal("k", "Kitchen", "another-token")
        assertNull(lan.finder().provenAddress(saved))
        assertNull(lan.finder(onWifi = { false }).provenAddress(saved))
        assertNull(lan.finder().provenAddress(CompanionSession(saved.device.copy(endpoint = "https://kitchen.example"), kitchen.token)))
        assertNoTokenSent()
    }

    @Test fun awayFromWifiNothingIsAsked() = runTest {
        assertNull(lan.finder(onWifi = { false }).find(listOf(lan.saved(kitchen, "192.168.1.20")), setOf("k")))
        assertTrue(lan.requests.isEmpty())
        assertEquals(0, lan.searches)
    }

    @Test fun addressesThatAPersonTypedInAndUnfinishedPairingsAreLeftAlone() = runTest {
        val typed = listOf("https://kitchen.example", "http://portal.local:8723").map {
            CompanionSession(lan.saved(kitchen, "192.168.1.20").device.copy(endpoint = it), kitchen.token) }
        val legacy = CompanionSession(lan.saved(living, "192.168.1.21").device.copy(id = "legacy:1"), living.token)
        for (session in typed + legacy) assertEquals(emptyMap<String, String>(), lan.finder().find(listOf(session), setOf(session.device.id)))
        assertTrue(lan.requests.isEmpty())
    }
}
