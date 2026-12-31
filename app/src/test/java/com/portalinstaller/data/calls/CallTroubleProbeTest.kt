/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.portalinstaller.data.calls

import com.portalinstaller.data.companion.CompanionClient
import com.portalinstaller.data.companion.CompanionHousehold
import com.portalinstaller.data.companion.CompanionResponse
import com.portalinstaller.data.companion.PortalTrouble
import java.io.IOException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

/** A 401 from the call routes means a lost pairing or another household key: one question tells which. */
class CallTroubleProbeTest {
    private val key = ByteArray(32) { it.toByte() }
    private val endpoint = CallEndpoint("s1", "http://kitchen:8723", "old-token")
    private val refused = CallClientException("unauthorized", 401)
    private var now = 1_000_000L
    private val asked = mutableListOf<String>()

    private fun probe(reply: () -> CompanionResponse) = CallTroubleProbe(CompanionClient { r ->
        asked += "${r.url} ${r.sessionToken}"
        reply()
    }) { now }

    private fun holds(fingerprint: String?) = CompanionResponse(200, if (fingerprint == null) """{"ok":true,"configured":false}"""
        else """{"ok":true,"configured":true,"fingerprint":"$fingerprint"}""")

    @Test fun aRemovedPhoneIsNotAKeyProblem() = runTest {
        val probe = probe { CompanionResponse(401, """{"ok":false,"error":"unauthorized"}""") }
        assertEquals(PortalTrouble.PAIRING_ENDED, probe.of(endpoint, key, refused))
        assertEquals(listOf("http://kitchen:8723/remote/household old-token"), asked)
    }

    @Test fun anotherKeyOrNoneIsAKeyProblem() = runTest {
        assertEquals(PortalTrouble.KEY_DIFFERS, probe { holds("abcd1234") }.of(endpoint, key, refused))
        assertEquals(PortalTrouble.KEY_DIFFERS, probe { holds(null) }.of(endpoint, key, refused))
        asked.clear()
        assertEquals(PortalTrouble.KEY_DIFFERS, probe { error("not asked") }.of(endpoint, key, CallClientException("no_household_key", 503)))
        assertEquals(emptyList<String>(), asked)
    }

    @Test fun withTheSameKeyPairingAgainIsNotOffered() = runTest {
        assertEquals(PortalTrouble.AWAY, probe { holds(CompanionHousehold.fingerprint(key)) }.of(endpoint, key, refused))
        assertEquals(PortalTrouble.AWAY, probe { throw IOException("gone") }.of(endpoint, key, refused))
    }

    @Test fun otherFailuresAskNothing() = runTest {
        val probe = probe { error("not asked") }
        assertEquals(PortalTrouble.AWAY, probe.of(endpoint, key, IOException("down")))
        assertEquals(PortalTrouble.AWAY, probe.of(endpoint, key, CallClientException("reply signature invalid")))
        assertEquals(PortalTrouble.AWAY, probe.of(endpoint, key, CallClientException("not_for_this_portal", 403)))
        assertEquals(PortalTrouble.NEEDS_UPDATE, probe.of(endpoint, key, CallClientException("not_found", 404)))
    }

    @Test fun repeatedPollsAskRarelyButANewPairingAsksAtOnce() = runTest {
        val probe = probe { holds("abcd1234") }
        repeat(5) { probe.of(endpoint, key, refused) }
        assertEquals(1, asked.size)
        probe.of(CallEndpoint("s1", endpoint.baseUrl, "new-token"), key, refused)
        assertEquals(2, asked.size)
        now += CallTroubleProbe.AGAIN_MS
        probe.of(CallEndpoint("s1", endpoint.baseUrl, "new-token"), key, refused)
        assertEquals(3, asked.size)
    }
}
