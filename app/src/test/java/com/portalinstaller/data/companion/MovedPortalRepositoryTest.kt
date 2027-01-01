/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.portalinstaller.data.companion

import java.io.IOException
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

    private fun TestScope.repository(store: Store, onWifi: () -> Boolean = { true }): CompanionRepository {
        val io = UnconfinedTestDispatcher(testScheduler)
        return CompanionRepository(CompanionClient(lan), store, backgroundScope, io, preloadManagement = false, troubles = board,
            clock = { testScheduler.currentTime }, finder = lan.finder(onWifi, io))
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

    /** As the open app does it. */
    private suspend fun open(repo: CompanionRepository, ms: Long) {
        repeat((ms / CompanionRepository.LOOK_AGAIN_MS).toInt()) { delay(CompanionRepository.LOOK_AGAIN_MS); repo.lookAgain() }
    }

    @Test fun aPortalThatIsOffIsLookedForEverLessOften() = runTest {
        val store = Store(listOf(lan.saved(kitchen, "192.168.1.20")))
        val repo = repository(store)
        repo.ready.join()
        repo.selectDevice("k").join()
        open(repo, 60_000)
        assertEquals("at the start and soon again", 2, lan.searches)
        open(repo, 4 * 60_000)
        assertEquals("then after one and two minutes", 4, lan.searches)
        open(repo, 30 * 60_000)
        assertTrue("in half an hour: ${lan.searches - 4}", lan.searches - 4 in 4..6)
        val before = lan.searches
        delay(60 * 60_000)
        assertEquals("nothing with the app closed", before, lan.searches)
        assertTrue(store.saves.isEmpty())
    }

    /** The search can do nothing for an address that somebody typed in. It must not make it start again with every failure. */
    @Test fun anOpenPortalTheSearchCannotHelpKeepsThePauses() = runTest {
        val typed = CompanionSession(lan.saved(kitchen, "192.168.1.20").device.copy(endpoint = "http://kitchen.local:8723"), kitchen.token)
        val repo = repository(Store(listOf(typed, lan.saved(living, "192.168.1.21"))))
        repo.ready.join()
        repo.selectDevice("k").join()
        for (second in 10..600 step 10) {
            delay(10_000)
            if (second % 30 == 0) repo.refreshStatus().join()
            if (second % 20 == 0) repo.lookAgain()
        }
        assertTrue("in ten minutes: ${lan.searches}", lan.searches in 4..7)
    }

    @Test fun anOpenPortalThatIsThereButFailsIsNotAskedAllTheTime() = runTest {
        lan.at["192.168.1.20"] = MovedPortalsLan.Device { request, host, port ->
            if (!request.url.endsWith("/whereis")) throw IOException("busy")
            kitchen.answer(request, host, port)
        }
        val repo = repository(Store(listOf(lan.saved(kitchen, "192.168.1.20"))))
        repo.ready.join()
        repo.selectDevice("k").join()
        repeat(20) { delay(30_000); repo.refreshStatus().join() }
        val questions = lan.requests.count { it.url.endsWith("/whereis") }
        assertTrue("in ten minutes: $questions", questions in 4..7)
        assertEquals(0, lan.searches)
    }

    @Test fun whenEveryPortalIsThereNothingIsSearched() = runTest {
        lan.at["192.168.1.20"] = kitchen
        val repo = repository(Store(listOf(lan.saved(kitchen, "192.168.1.20"))))
        repo.ready.join()
        delay(1_000)
        val asked = lan.requests.size
        open(repo, 60 * 60_000)
        assertEquals(asked, lan.requests.size)
        assertEquals(0, lan.searches)
    }

    /** The router starts again: the Portal is silent first, and has its new address a minute later. */
    @Test fun aPortalThatMovesWhileTheAppIsOpenIsFoundSoonAfterItIsBack() = runTest {
        lan.at["192.168.1.20"] = kitchen
        val store = Store(listOf(lan.saved(kitchen, "192.168.1.20")))
        val repo = repository(store)
        repo.ready.join()
        repo.selectDevice("k").join()
        open(repo, 60_000)
        lan.at.clear()
        repo.refreshStatus().join()
        open(repo, 60_000)
        lan.at["192.168.1.30"] = kitchen
        lan.announced += "Kitchen" to "192.168.1.30"
        open(repo, 2 * 60_000)
        delay(10_000)
        assertEquals(url("192.168.1.30"), store.sessions.single().device.endpoint)
        assertEquals(CompanionConnection.CONNECTED, repo.state.value.connection)
    }

    @Test fun anotherNetworkStartsASearchAtOnce() = runTest {
        val store = Store(listOf(lan.saved(kitchen, "192.168.1.20")))
        val repo = repository(store)
        repo.ready.join()
        repo.onNetwork("wifi 1")
        open(repo, 20 * 60_000)
        val before = lan.searches
        repo.onNetwork("wifi 1")
        delay(1_000)
        assertEquals("the same one is no news", before, lan.searches)
        lan.at["192.168.1.30"] = kitchen
        lan.announced += "Kitchen" to "192.168.1.30"
        repo.onNetwork(null)
        repo.onNetwork("wifi 2")
        delay(10_000)
        assertEquals(before + 1, lan.searches)
        assertEquals(url("192.168.1.30"), store.sessions.single().device.endpoint)
    }

    @Test fun theFirstWordAboutTheNetworkIsNoChange() = runTest {
        val repo = repository(Store(listOf(lan.saved(kitchen, "192.168.1.20"))))
        repo.ready.join()
        repo.onNetwork("wifi 1")
        delay(15_000)
        assertEquals(1, lan.searches)
    }

    /** Android tells of the Wi-Fi a moment before it uses it. */
    @Test fun aSearchThatCameTooEarlyIsMadeUpFor() = runTest {
        var wifi = false
        lan.at["192.168.1.30"] = kitchen
        lan.announced += "Kitchen" to "192.168.1.30"
        val store = Store(listOf(lan.saved(kitchen, "192.168.1.20")))
        val repo = repository(store) { wifi }
        repo.ready.join()
        repo.onNetwork("wifi 1")
        delay(1_000)
        assertEquals(0, lan.searches)
        wifi = true
        open(repo, 40_000)
        assertEquals(url("192.168.1.30"), store.sessions.single().device.endpoint)
    }

    /** Busy Wi-Fi: the open Portal misses one question and then proves itself where it always was. */
    @Test fun aPortalThatMissedOneQuestionKeepsItsOpenPage() = runTest {
        var missed = 0
        lan.at["192.168.1.20"] = MovedPortalsLan.Device { request, host, port ->
            if (request.url.endsWith("/whereis") && missed++ == 0) throw IOException("lost")
            kitchen.answer(request, host, port)
        }
        lan.announced += "Kitchen" to "192.168.1.20"
        val store = Store(listOf(lan.saved(kitchen, "192.168.1.20")))
        val repo = repository(store)
        repo.ready.join()
        repo.selectDevice("k").join()
        val page = repo.state.value.sessionGeneration
        delay(20_000)
        assertEquals("missed once, then proven", 2, missed)
        assertEquals(page, repo.state.value.sessionGeneration)
        assertEquals(CompanionConnection.CONNECTED, repo.state.value.connection)
        assertTrue(store.saves.isEmpty())
    }

    @Test fun aNewPortalAtALostOnesAddressDoesNotCostTheLostOneItsPairing() = runTest {
        val newcomer = lan.Portal("n", "Bath", "token-new")
        lan.at["192.168.1.20"] = MovedPortalsLan.Device { request, host, port ->
            if (request.url.endsWith("/pair")) CompanionResponse(200, """{"ok":true,"token":"${newcomer.token}","name":"Bath"}""")
            else newcomer.answer(request, host, port)
        }
        val store = Store(listOf(lan.saved(kitchen, "192.168.1.20")))
        val repo = repository(store)
        repo.ready.join()
        repo.pair("192.168.1.20", "123456").join()
        assertEquals(mapOf("k" to PortalAddress.UNKNOWN, "n" to url("192.168.1.20")),
            store.sessions.associate { it.device.id to it.device.endpoint })
        assertEquals(kitchen.token, store.sessions.first { it.device.id == "k" }.token)

        // It turns up later, and the old pairing is enough.
        delay(10 * 60_000)
        lan.at["192.168.1.30"] = kitchen
        lan.announced += "Kitchen" to "192.168.1.30"
        repo.selectDevice("k").join()
        delay(10_000)
        assertEquals(CompanionConnection.CONNECTED, repo.state.value.connection)
        assertEquals(url("192.168.1.30"), repo.state.value.activeDevice?.endpoint)
    }

    @Test fun aPairingWithoutAnIdLosesAnAddressThatIsAnothersNow() = runTest {
        lan.at["192.168.1.30"] = kitchen
        lan.announced += "Kitchen" to "192.168.1.30"
        val unfinished = CompanionSession(lan.saved(living, "192.168.1.30").device.copy(id = "legacy:1"), living.token)
        val store = Store(listOf(lan.saved(kitchen, "192.168.1.20"), unfinished))
        repository(store).ready.join()
        delay(10_000)
        assertEquals(listOf(listOf(url("192.168.1.30"), PortalAddress.UNKNOWN)), store.saves)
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
