/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.portalinstaller.data.companion

import java.io.IOException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** One reason per Portal: away, pairing ended, another household key, or too old. */
@OptIn(ExperimentalCoroutinesApi::class)
class PortalTroubleTest {
    private val session = CompanionSession(CompanionDevice("a", "Kitchen", "http://a:8723"), "fixture-token")

    @Test fun everyReasonComesFromWhatThePortalSaid() {
        assertEquals(PortalTrouble.PAIRING_ENDED, PortalTrouble.of(401, "unauthorized"))
        assertEquals(PortalTrouble.PAIRING_ENDED, PortalTrouble.of(403, "unauthorized"))
        assertEquals(PortalTrouble.KEY_DIFFERS, PortalTrouble.of(403, "pair_again"))
        assertEquals(PortalTrouble.KEY_DIFFERS, PortalTrouble.of(503, "no_household_key"))
        assertEquals(PortalTrouble.NEEDS_UPDATE, PortalTrouble.of(404, "not_found"))
        assertEquals(PortalTrouble.AWAY, PortalTrouble.of(IOException("down")))
        assertTrue(PortalTrouble.PAIRING_ENDED.pairAgain && PortalTrouble.KEY_DIFFERS.pairAgain)
        assertFalse(PortalTrouble.AWAY.pairAgain || PortalTrouble.NEEDS_UPDATE.pairAgain)
    }

    @Test fun aRefusalFromAPortalThatKnowsThisPhoneIsNoTrouble() {
        for (code in listOf("sharing_off", "refused", "not_for_this_portal", "delete_failed", "not_readable")) assertNull(code, PortalTrouble.of(403, code))
        assertNull(PortalTrouble.of(404, "unknown_reminder"))
        assertNull(PortalTrouble.of(429, "rate_limited"))
    }

    @Test fun theBoardForgetsATroubleOnlyWhenItIsOver() {
        val board = PortalTroubleBoard()
        board.report("a", PortalTrouble.PAIRING_ENDED)
        board.report("a", PortalTrouble.AWAY)
        board.report("a", null)
        assertEquals(PortalTrouble.PAIRING_ENDED, board.state.value.of("a"))
        assertNull(board.state.value.of("b"))
        board.answered("a")
        assertNull(board.state.value.of("a"))
        board.report("a", PortalTrouble.KEY_DIFFERS)
        board.answered("a")
        assertEquals("the doorbell doesn't need the key", PortalTrouble.KEY_DIFFERS, board.state.value.of("a"))
        board.clear("a")
        assertNull(board.state.value.of("a"))
    }

    private class Keys(private val held: ByteArray?) : HouseholdKeySource {
        override fun key() = held ?: ByteArray(32)
        override fun peek() = held
        override fun confirmed() = held != null
    }

    @Test fun aRefusedHouseholdKeyIsNotedAndClearedOnceItMatches() = runTest {
        val key = ByteArray(32) { it.toByte() }
        val board = PortalTroubleBoard()
        val refusing = CompanionClient { r ->
            if (r.method == "GET") CompanionResponse(200, """{"ok":true,"configured":true,"fingerprint":"abcd1234"}""")
            else CompanionResponse(403, """{"ok":false,"error":"pair_again"}""")
        }
        try { CompanionHousehold.provision(refusing, session, Keys(key), board, justPaired = true); fail("refused") } catch (e: CompanionException) {
            assertEquals("pair_again", e.error.code)
        }
        assertEquals(PortalTrouble.KEY_DIFFERS, board.state.value.of("a"))
        val same = CompanionHousehold.fingerprint(key)
        val matching = CompanionClient { CompanionResponse(200, """{"ok":true,"configured":true,"fingerprint":"$same"}""") }
        assertTrue(CompanionHousehold.provision(matching, session, Keys(key), board, justPaired = false))
        assertNull(board.state.value.of("a"))
    }

    private inner class Store(private val saved: List<CompanionSession> = listOf(session)) : CompanionSessionStore {
        override suspend fun load() = saved
        override suspend fun save(sessions: List<CompanionSession>) = Unit
    }

    private fun portal(status: Int, code: String) = CompanionTransport { r ->
        val route = r.url.substringAfter("/remote/")
        if (route == "routines" || route == "music") CompanionResponse(status, """{"ok":false,"error":"$code"}""")
        else CompanionResponse(200, """{"ok":true,"deviceId":"a","capabilities":{},"np":{}}""")
    }

    @Test fun onlyALostPairingEndsTheSessionForAFeatureOrMusic() = runTest {
        for ((status, code, expected) in listOf(
            Triple(403, "refused", CompanionConnection.CONNECTED),
            Triple(403, "sharing_off", CompanionConnection.CONNECTED),
            Triple(401, "unauthorized", CompanionConnection.UNAUTHORIZED),
        )) for (music in listOf(false, true)) {
            val repo = CompanionRepository(CompanionClient(portal(status, code)), Store(), backgroundScope,
                UnconfinedTestDispatcher(testScheduler), preloadManagement = false)
            repo.ready.join()
            repo.selectDevice("a").join()
            val key = "a:${repo.state.value.sessionGeneration}"
            try {
                if (music) repo.readMusic(key) else repo.featureRequest(key, "routines")
                fail("$code must reach the caller")
            } catch (e: CompanionException) { assertEquals(code, e.error.code) }
            assertEquals("$code music=$music", expected, repo.state.value.connection)
        }
    }

    @Test fun pairingAgainClearsTheCard() = runTest {
        val board = PortalTroubleBoard()
        board.report("a", PortalTrouble.PAIRING_ENDED)
        val repo = CompanionRepository(CompanionClient { r ->
            if (r.url.endsWith("/pair")) CompanionResponse(200, """{"ok":true,"token":"fresh","name":"Kitchen"}""")
            else CompanionResponse(200, """{"ok":true,"deviceId":"a","capabilities":{},"np":{}}""")
        }, Store(), backgroundScope, UnconfinedTestDispatcher(testScheduler), preloadManagement = false, troubles = board)
        repo.ready.join()
        repo.pair("http://a:8723", "123456").join()
        assertNull(board.state.value.of("a"))
    }
}
