/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.portalinstaller.data.companion

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** `refused` in a settings answer: a clear sentence, the rest applied, and no retry that can't work. */
@OptIn(ExperimentalCoroutinesApi::class)
class PortalOnlySettingsTest {
    private val session = CompanionSession(CompanionDevice("a", "Living", "http://a:8723"), "fixture-token")

    private class Store(private val session: CompanionSession) : CompanionSessionStore {
        override suspend fun load() = listOf(session)
        override suspend fun save(sessions: List<CompanionSession>) = Unit
    }

    /** Refuses what the launcher refuses; [rejects] keys come back neither applied nor refused. */
    private class Portal(var rejects: Set<String> = emptySet()) : CompanionTransport {
        val sent = mutableListOf<Set<String>>()
        override suspend fun execute(request: CompanionRequest): CompanionResponse {
            if (request.method != "POST") return CompanionResponse(200, SCHEMA)
            val body = JSONObject(request.body!!)
            val values = body.getJSONObject("values")
            val keys = values.keys().asSequence().toSet()
            sent += keys
            val refused = keys.filter { it == "dropInsOn" || it == "wakeOnScreens" && values.get(it) != false }
            return CompanionResponse(200, JSONObject().put("ok", true).put("applied", JSONArray(keys - refused.toSet() - rejects))
                .put("refused", JSONArray(refused)).put("domain", JSONObject().put("id", body.getString("domain"))).toString())
        }
    }

    private suspend fun TestScope.repository(portal: Portal): CompanionRepository {
        val repo = CompanionRepository(CompanionClient(portal), Store(session), backgroundScope, UnconfinedTestDispatcher(testScheduler))
        repo.ready.join(); repo.selectDevice("a").join()
        return repo
    }

    private fun CompanionRepository.item() = state.value.groupOperations.single().items.single()

    @Test fun turningOnALockedSwitchSaysWhoCan() = runTest {
        val portal = Portal()
        val repo = repository(portal)
        repo.writeSelectedSettings("jarvis", JSONObject().put("wakeOnScreens", true)).join()
        assertEquals(GroupWorkStatus.PORTAL_ONLY, repo.item().status)
        assertEquals("Only someone at Living can turn this on.", repo.item().detail)
        val operation = repo.state.value.groupOperations.single()
        assertFalse(operation.retryable || operation.running)
        repo.retryGroupOperation(operation.id).join()
        assertEquals(1, portal.sent.size)
    }

    @Test fun turningJarvisOffFromThePhoneStillWorks() = runTest {
        val repo = repository(Portal())
        repo.writeSelectedSettings("jarvis", JSONObject().put("wakeOnScreens", false)).join()
        assertEquals(GroupWorkStatus.SUCCEEDED, repo.item().status)
    }

    @Test fun dropInsCantBeTurnedOffEither() = runTest {
        val repo = repository(Portal())
        repo.writeSelectedSettings("jarvis", JSONObject().put("dropInsOn", false)).join()
        assertEquals("Only someone at Living can change this.", repo.item().detail)
    }

    @Test fun appliedAndRefusedTogetherNamesTheOneThatStayed() = runTest {
        val repo = repository(Portal())
        repo.writeSelectedSettings("jarvis", JSONObject().put("wakeOnScreens", true).put("wakeSound", true)).join()
        assertEquals(GroupWorkStatus.PORTAL_ONLY, repo.item().status)
        assertEquals("Only someone at Living can turn on “Hey Jarvis on this Portal”. The rest is saved.", repo.item().detail)
    }

    @Test fun aRetryLeavesTheLockedSwitchOutAndStillSaysSo() = runTest {
        val portal = Portal(rejects = setOf("wakeSound"))
        val repo = repository(portal)
        repo.writeSelectedSettings("jarvis", JSONObject().put("wakeOnScreens", true).put("wakeSound", true)).join()
        assertEquals(GroupWorkStatus.FAILED, repo.item().status)
        assertTrue(repo.item().detail!!.startsWith("Portal rejected: wakeSound."))
        assertTrue(repo.item().detail!!.endsWith("Only someone at Living can turn on “Hey Jarvis on this Portal”."))
        portal.rejects = emptySet()
        repo.retryGroupOperation(repo.state.value.groupOperations.single().id).join()
        assertEquals(setOf("wakeSound"), portal.sent.last())
        assertEquals(GroupWorkStatus.PORTAL_ONLY, repo.item().status)
    }

    @Test fun theActivePortalsOwnWriteSaysTheSame() = runTest {
        val repo = repository(Portal())
        repo.writeSettings("jarvis", JSONObject().put("wakeOnScreens", true)).join()
        assertEquals("Only someone at Living can turn this on.", repo.state.value.error?.message)
        assertEquals(CompanionConnection.CONNECTED, repo.state.value.connection)
    }

    @Test fun anOlderPortalRefusesNothing() {
        assertEquals(emptySet<String>(), PortalOnlySettings.refused(JSONObject("""{"ok":true,"applied":[]}""")))
        assertEquals(setOf("a"), PortalOnlySettings.refused(JSONObject("""{"refused":["a",3,null]}""")))
    }

    private companion object {
        const val SCHEMA = """{"ok":true,"name":"Living","capabilities":{},"np":{},"settings":{"domains":[{"id":"jarvis","title":"Jarvis","controls":[
            {"key":"wakeOnScreens","title":"Hey Jarvis on this Portal","type":"bool","value":false},
            {"key":"wakeSound","title":"Sound when it hears you","type":"bool","value":false},
            {"key":"dropInsOn","title":"Drop-ins on this Portal","type":"bool","value":true}]}]}}"""
    }
}
