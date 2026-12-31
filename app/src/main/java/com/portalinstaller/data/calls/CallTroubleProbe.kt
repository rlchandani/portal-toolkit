/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.portalinstaller.data.calls

import com.portalinstaller.data.companion.CompanionClient
import com.portalinstaller.data.companion.CompanionDevice
import com.portalinstaller.data.companion.CompanionHousehold
import com.portalinstaller.data.companion.CompanionSession
import com.portalinstaller.data.companion.PortalTrouble
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withTimeout

/**
 * Why a call poll failed. The call routes answer 401 both to a phone they don't know and to a
 * signature made with another household key, so a 401 is followed by one ordinary question, "which
 * key do you hold?", at most every [AGAIN_MS] per pairing.
 */
class CallTroubleProbe(private val client: CompanionClient, private val clock: () -> Long = System::currentTimeMillis) {
    private class Asked(val token: String, val atMs: Long, val trouble: PortalTrouble?)
    private val asked = ConcurrentHashMap<String, Asked>()

    /** Null: the pairing and the key are both right, and it still refused (clocks far apart, say): pairing again wouldn't help. */
    suspend fun of(endpoint: CallEndpoint, key: ByteArray, error: Exception): PortalTrouble? {
        val refused = error as? CallClientException
        val trouble = PortalTrouble.of(refused?.status, refused?.message) ?: PortalTrouble.AWAY
        if (trouble != PortalTrouble.PAIRING_ENDED) return trouble
        val now = clock()
        asked[endpoint.sessionId]?.takeIf { it.token == endpoint.token && now - it.atMs in 0 until AGAIN_MS }?.let { return it.trouble }
        return ask(endpoint, key).also { asked[endpoint.sessionId] = Asked(endpoint.token, now, it) }
    }

    private suspend fun ask(endpoint: CallEndpoint, key: ByteArray): PortalTrouble? = try {
        val session = CompanionSession(CompanionDevice(endpoint.sessionId, "", endpoint.baseUrl), endpoint.token)
        val held = withTimeout(ANSWER_MS) { client.get(session, CompanionHousehold.ROUTE) }
        if (CompanionHousehold.needsProvision(held, key)) PortalTrouble.KEY_DIFFERS else null
    } catch (e: TimeoutCancellationException) { PortalTrouble.AWAY }
    catch (e: CancellationException) { throw e }
    catch (e: IOException) { PortalTrouble.of(e) ?: PortalTrouble.AWAY }

    companion object {
        const val AGAIN_MS = 15_000L
        const val ANSWER_MS = 4_000L
    }
}
