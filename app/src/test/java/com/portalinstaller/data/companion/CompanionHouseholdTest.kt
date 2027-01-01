package com.portalinstaller.data.companion

import android.util.Log
import java.io.IOException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito

/** The phone provisions one household key to every paired Portal (contract with the Portal app). */
@OptIn(ExperimentalCoroutinesApi::class)
class CompanionHouseholdTest {
    private val key = ByteArray(32) { it.toByte() }

    @Test fun fingerprintMatchesThePortalAlgorithm() {
        // Same input as the Portal's HouseholdKeyTest-equivalent: sha256("immortal-household-fp" + key), 8 hex chars.
        val fp = CompanionHousehold.fingerprint(key)
        assertEquals(8, fp.length)
        assertEquals("9b237533", fp) // known answer, identical on the Portal (HouseholdMessageTest)
        assertEquals(fp, CompanionHousehold.fingerprint(key.copyOf()))
        assertTrue(fp.all { it in '0'..'9' || it in 'a'..'f' })
    }

    @Test fun provisionsOnlyWhenThePortalLacksOrDiffersFromOurKey() {
        val ours = CompanionHousehold.fingerprint(key)
        assertTrue(CompanionHousehold.needsProvision(JSONObject().put("ok", true).put("configured", false), key))
        assertTrue(CompanionHousehold.needsProvision(JSONObject().put("ok", true).put("configured", true).put("fingerprint", "deadbeef"), key))
        assertFalse(CompanionHousehold.needsProvision(JSONObject().put("ok", true).put("configured", true).put("fingerprint", ours), key))
    }

    @Test fun keyHexIsLowercaseAndLossless() {
        val hex = CompanionHousehold.hex(key)
        assertEquals(64, hex.length)
        assertEquals("000102030405", hex.take(12))
    }

    private val other = ByteArray(32) { (it + 7).toByte() }
    private fun remote(fp: String?) = JSONObject().put("ok", true).put("configured", fp != null)
        .put("fingerprint", fp ?: JSONObject.NULL)

    @Test fun aNewPhoneAdoptsThePortalsKeyInsteadOfReplacingIt() {
        val portalFp = CompanionHousehold.fingerprint(other)
        assertEquals(HouseholdPlan.ADOPT, CompanionHousehold.plan(remote(portalFp), local = null, confirmed = false))
        // Even if this phone already minted a key of its own before pairing.
        assertEquals(HouseholdPlan.ADOPT, CompanionHousehold.plan(remote(portalFp), local = key, confirmed = false))
    }

    @Test fun aConfirmedPhoneKeepsProvisioningItsKey() {
        assertEquals(HouseholdPlan.PUSH, CompanionHousehold.plan(remote("deadbeef"), local = key, confirmed = true))
        assertEquals(HouseholdPlan.PUSH, CompanionHousehold.plan(remote(null), local = key, confirmed = true))
    }

    @Test fun aPortalWithoutAKeyGetsOursAndAMatchIsInSync() {
        assertEquals(HouseholdPlan.PUSH, CompanionHousehold.plan(remote(null), local = null, confirmed = false))
        val ours = CompanionHousehold.fingerprint(key)
        assertEquals(HouseholdPlan.IN_SYNC, CompanionHousehold.plan(remote(ours), local = key, confirmed = false))
        assertEquals(HouseholdPlan.IN_SYNC, CompanionHousehold.plan(remote(ours), local = key, confirmed = true))
    }

    private class Keys(var key: ByteArray?, var sure: Boolean) : HouseholdKeySource {
        override fun key() = key ?: ByteArray(32).also { key = it }
        override fun peek() = key
        override fun confirmed() = sure
        override fun adopt(key: ByteArray) { this.key = key; sure = true }
        override fun markConfirmed() { sure = true }
    }
    private val session = CompanionSession(CompanionDevice("k", "Kitchen", "http://192.168.1.20:8723"), "token")

    /** Somebody else has the Portal's old address and says whatever gets him the key. */
    private class Stranger(private val fingerprint: String?, private val own: ByteArray) : CompanionTransport {
        val requests = mutableListOf<CompanionRequest>()
        override suspend fun execute(request: CompanionRequest): CompanionResponse {
            requests += request
            return CompanionResponse(200, JSONObject().put("ok", true).put("configured", fingerprint != null)
                .put("fingerprint", fingerprint ?: JSONObject.NULL).put("key", CompanionHousehold.hex(own)).toString())
        }
    }

    @Test fun atAnAppStartTheKeyIsNeitherGivenNorTaken() = runTest {
        for (said in listOf(null, "deadbeef", CompanionHousehold.fingerprint(other))) for (sure in listOf(true, false)) {
            val stranger = Stranger(said, other)
            val keys = Keys(key, sure)
            val board = PortalTroubleBoard()
            assertFalse(CompanionHousehold.provision(CompanionClient(stranger), session, keys, board, justPaired = false))
            assertEquals("only a question", listOf("GET"), stranger.requests.map { it.method })
            assertTrue(stranger.requests.none { CompanionHousehold.hex(key) in it.body.orEmpty() || CompanionHousehold.hex(key) in it.url })
            assertTrue("this phone keeps its key", key.contentEquals(keys.key))
            assertEquals(sure, keys.sure)
            assertEquals("the page offers to pair again, as before", PortalTrouble.KEY_DIFFERS, board.state.value.of("k"))
        }
    }

    @Test fun afterPairingTheKeyIsGivenAndTaken() = runTest {
        val sent = mutableListOf<String>()
        val empty = CompanionClient(CompanionTransport { request ->
            request.body?.let { sent += it }
            CompanionResponse(200, JSONObject().put("ok", true).put("configured", false)
                .put("fingerprint", if (request.body == null) JSONObject.NULL else CompanionHousehold.fingerprint(key)).toString())
        })
        assertTrue(CompanionHousehold.provision(empty, session, Keys(key, true), PortalTroubleBoard(), justPaired = true))
        assertEquals(CompanionHousehold.hex(key), JSONObject(sent.single()).getString("key"))

        val fresh = Keys(null, false)
        val household = Stranger(CompanionHousehold.fingerprint(other), other) // here it is the real Portal
        assertTrue(CompanionHousehold.provision(CompanionClient(household), session, fresh, PortalTroubleBoard(), justPaired = true))
        assertTrue(other.contentEquals(fresh.key))
    }

    /** The whole app's way: an old address at the start, then a pairing somewhere else. */
    @Test fun onlyTheAddressThatWasJustPairedGetsTheKey() = runTest {
        Mockito.mockStatic(Log::class.java).use {
            val requests = mutableListOf<CompanionRequest>()
            val everybody = CompanionClient(CompanionTransport { request ->
                requests += request
                CompanionResponse(200, when {
                    request.url.endsWith("/pair") -> """{"ok":true,"token":"fresh","name":"Bath"}"""
                    request.url.endsWith("/household") -> """{"ok":true,"configured":false,"fingerprint":"${CompanionHousehold.fingerprint(key)}"}"""
                    else -> """{"ok":true,"deviceId":"${if (".30" in request.url) "b" else "k"}","capabilities":{},"np":{}}"""
                })
            })
            val store = object : CompanionSessionStore {
                override suspend fun load() = listOf(session)
                override suspend fun save(sessions: List<CompanionSession>) = Unit
            }
            val repo = CompanionRepository(everybody, store, backgroundScope, UnconfinedTestDispatcher(testScheduler),
                preloadManagement = false, household = Keys(key, true))
            repo.ready.join()
            repo.pair("192.168.1.30", "123456").join()
            delay(1_000)
            val withKey = requests.filter { CompanionHousehold.hex(key) in it.body.orEmpty() || CompanionHousehold.hex(key) in it.url }
            assertEquals(listOf("http://192.168.1.30:8723/remote/household"), withKey.map { it.url })
            assertTrue("the old one was asked", requests.any { it.url == "http://192.168.1.20:8723/remote/household" && it.method == "GET" })
        }
    }

    @Test fun aLostRequestRightAfterPairingIsRepeatedButARefusalStands() = runTest {
        var asked = 0
        val busy = CompanionClient(CompanionTransport { request ->
            if (asked++ < 2) throw IOException("lost")
            CompanionResponse(200, JSONObject().put("ok", true).put("configured", true)
                .put("fingerprint", CompanionHousehold.fingerprint(key)).toString())
        })
        assertTrue(CompanionHousehold.provision(busy, session, Keys(key, true), PortalTroubleBoard(), justPaired = true, retriesMs = listOf(5_000, 30_000)))
        assertEquals(3, asked)

        var gone = 0
        val board = PortalTroubleBoard()
        val silent = CompanionClient(CompanionTransport { gone++; throw IOException("lost") })
        assertFalse(CompanionHousehold.provision(silent, session, Keys(key, true), board, justPaired = true,
            retriesMs = listOf(5_000, 30_000), stillPaired = { false }))
        assertEquals("the pairing was removed meanwhile", 1, gone)
        assertEquals("and nobody is asked to pair again", null, board.state.value.of("k"))

        var refused = 0
        val refusing = CompanionClient(CompanionTransport { refused++; CompanionResponse(403, """{"ok":false,"error":"pair_again"}""") })
        assertTrue(runCatching { CompanionHousehold.provision(refusing, session, Keys(key, true), PortalTroubleBoard(), justPaired = true,
            retriesMs = listOf(5_000, 30_000)) }.exceptionOrNull() is CompanionException)
        assertEquals(1, refused)
    }

    @Test fun anAdoptedKeyMustMatchTheFingerprintThePortalAdvertised() {
        val portalFp = CompanionHousehold.fingerprint(other)
        val reply = JSONObject().put("ok", true).put("key", CompanionHousehold.hex(other))
        assertTrue(other.contentEquals(CompanionHousehold.adoptedKey(reply, portalFp)))
        assertEquals(null, CompanionHousehold.adoptedKey(reply, "deadbeef"))
        assertEquals(null, CompanionHousehold.adoptedKey(JSONObject().put("key", "zz"), portalFp))
        assertEquals(null, CompanionHousehold.adoptedKey(JSONObject().put("key", CompanionHousehold.hex(other).take(40)), portalFp))
    }
}
