/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.portalinstaller.data.calls

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CallParkLoopTest {
    private fun portal(address: String) = CallEndpoint("k", "http://$address:8723", "token")
    private fun listening(rounds: Int): (Long, Long) -> CallStandbyPolicy.Plan? {
        var left = rounds
        return { asked, granted -> if (left-- == 0) null else CallStandbyPolicy.plan(false, false, CallStandbyPolicy.Mode.LISTENING, asked, granted) }
    }

    @Test fun afterAFailureTheNewAddressIsAskedNext() = runTest {
        var saved = portal("192.168.1.20")
        var known = saved
        val asked = mutableListOf<String>()
        CallParkLoop.run({ known }, { known = saved }, listening(3)) { endpoint, wait ->
            asked += endpoint.baseUrl
            // The app finds it at .30 while the request to .20 is under way.
            if (endpoint.baseUrl.contains(".20")) { saved = portal("192.168.1.30"); null } else wait
        }
        assertEquals(listOf("http://192.168.1.20:8723", "http://192.168.1.30:8723", "http://192.168.1.30:8723"), asked)
        assertTrue("within seconds", testScheduler.currentTime < 10_000)
    }

    @Test fun anAddressLearnedElsewhereIsTakenWithTheNextRequest() = runTest {
        var known = portal("192.168.1.20")
        val asked = mutableListOf<String>()
        CallParkLoop.run({ known }, { throw AssertionError("nothing failed") }, listening(2)) { endpoint, wait ->
            asked += endpoint.baseUrl
            known = portal("192.168.1.30")
            wait
        }
        assertEquals(listOf("http://192.168.1.20:8723", "http://192.168.1.30:8723"), asked)
    }

    @Test fun aPortalThatIsNoLongerPairedIsLeftAlone() = runTest {
        var known: CallEndpoint? = portal("192.168.1.20")
        var asked = 0
        CallParkLoop.run({ known }, { known = null }, listening(5)) { _, _ -> asked++; null }
        assertEquals(1, asked)
    }

    @Test fun aPortalWithoutRoomToWaitIsAskedEveryFewSeconds() = runTest {
        val waits = mutableListOf<Long>()
        CallParkLoop.run({ portal("192.168.1.20") }, {}, listening(3)) { _, wait -> waits += wait; 0L }
        assertEquals(listOf(CallWire.MAX_WAIT_MS, 0L), waits.take(2))
    }
}
