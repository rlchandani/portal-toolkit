/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.portalinstaller.data.companion

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class MovedPortalRepositoryTest {
    private val lan = MovedPortalsLan()
    private val kitchen = lan.Portal("k", "Kitchen", "token-kitchen")
    private val living = lan.Portal("l", "Living Area", "token-living")
    private val board = PortalTroubleBoard()

    private class Store(var sessions: List<CompanionSession>) : CompanionSessionStore {
        val saves = mutableListOf<List<String>>()
        override suspend fun load() = sessions
        override suspend fun save(sessions: List<CompanionSession>) {
            this.sessions = sessions
            saves += sessions.map { it.device.endpoint }
        }
    }

    private fun TestScope.repository(store: Store): CompanionRepository {
        val io = UnconfinedTestDispatcher(testScheduler)
        return CompanionRepository(CompanionClient(lan), store, backgroundScope, io, preloadManagement = false, troubles = board,
            clock = { testScheduler.currentTime }, finder = lan.finder(io = io))
    }
    private fun url(host: String) = "http://$host:8723"

    @Test fun theOpenPortalIsConnectedAgainAtItsNewAddress() = runTest {
        lan.at["192.168.1.20"] = kitchen
        val store = Store(listOf(lan.saved(kitchen, "192.168.1.20")))
        val repo = repository(store)
        repo.ready.join()
        repo.selectDevice("k").join()
        assertEquals(CompanionConnection.CONNECTED, repo.state.value.connection)
        delay(10 * 60_000)

        lan.at.clear()
        lan.at["192.168.1.30"] = kitchen
        lan.announced += "Kitchen" to "192.168.1.30"
        repo.refreshStatus().join()
        delay(10_000)
        assertEquals(CompanionConnection.CONNECTED, repo.state.value.connection)
        assertEquals(url("192.168.1.30"), repo.state.value.activeDevice?.endpoint)
        assertEquals(listOf(url("192.168.1.30")), store.sessions.map { it.device.endpoint })
        assertEquals("the pairing is the same", kitchen.token, store.sessions.single().token)
    }

    @Test fun twoThatChangedPlacesAreSavedInOneWrite() = runTest {
        lan.at["192.168.1.20"] = living
        lan.at["192.168.1.21"] = kitchen
        lan.announced += listOf("Kitchen" to "192.168.1.21", "Living Area" to "192.168.1.20")
        board.report("k", PortalTrouble.PAIRING_ENDED)
        val store = Store(listOf(lan.saved(kitchen, "192.168.1.20"), lan.saved(living, "192.168.1.21")))
        repository(store).ready.join()
        delay(10_000)
        assertEquals(listOf(listOf(url("192.168.1.21"), url("192.168.1.20"))), store.saves)
        assertEquals("it never ended", null, board.state.value.of("k"))
    }

    @Test fun aPortalThatIsOffIsLookedForEveryFiveMinutesAtMost() = runTest {
        val store = Store(listOf(lan.saved(kitchen, "192.168.1.20")))
        val repo = repository(store)
        repo.ready.join()
        repo.selectDevice("k").join()
        delay(20_000)
        val first = lan.searches
        assertTrue("at start, and once more for the open one", first in 1..2)
        repeat(8) { repo.refreshStatus().join(); delay(30_000) }
        assertEquals(first, lan.searches)
        delay(60_000)
        repo.refreshStatus().join(); delay(10_000)
        assertEquals(first + 1, lan.searches)
        assertTrue(store.saves.isEmpty())
    }

    @Test fun aPairingRemovedDuringTheSearchStaysRemoved() = runTest {
        val store = Store(listOf(lan.saved(kitchen, "192.168.1.20")))
        lateinit var repo: CompanionRepository
        var asked = 0
        lan.announced += "Kitchen" to "192.168.1.30"
        // Removed by the person just as the Portal proves itself.
        lan.at["192.168.1.30"] = MovedPortalsLan.Device { request, host, port ->
            asked++
            repo.forgetDevice("k")
            kitchen.answer(request, host, port)
        }
        repo = repository(store)
        repo.ready.join()
        delay(20_000)
        assertEquals(1, asked)
        assertTrue(store.sessions.isEmpty())
    }
}
