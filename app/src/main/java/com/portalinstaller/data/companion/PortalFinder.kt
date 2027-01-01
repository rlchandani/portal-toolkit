/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.portalinstaller.data.companion

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Finds paired Portals that have a new address, by their name on the network and the proof of [PortalAddressProof].
 * It sends no token, PIN, name or id: only questions that mean nothing to anybody but the right Portal.
 */
class PortalFinder(
    private val client: CompanionClient,
    private val discovery: CompanionDiscovery,
    private val onWifi: () -> Boolean,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    /**
     * [moved]: new addresses by Portal id, [PortalAddress.UNKNOWN] when the old one proved to be another Portal of ours
     * and the new one wasn't found. [missing]: every Portal that isn't at its address and wasn't found.
     */
    data class Outcome(val moved: Map<String, String> = emptyMap(), val missing: Set<String> = emptySet())

    /**
     * [unreachable]: Portals this phone just failed to use; what answers at their address without a proof isn't them.
     * Null when this phone isn't on Wi-Fi.
     */
    suspend fun search(sessions: List<CompanionSession>, unreachable: Set<String>): Outcome? =
        oneAtATime.withLock { searchNow(sessions, unreachable) }

    private suspend fun searchNow(sessions: List<CompanionSession>, unreachable: Set<String>): Outcome? {
        if (!onWifi()) return null
        // A pairing that never learned the Portal's id has nothing to compare an answer with.
        val known = sessions.filter { !it.device.id.startsWith(LEGACY) }
        val lost = coroutineScope { known.map { async { it to stateOf(it, known, unreachable) } }.awaitAll() }
            .filter { it.second != State.FINE }
        if (lost.isEmpty()) return Outcome()
        val given = lost.filter { it.second == State.TAKEN }.associate { it.first.device.id to PortalAddress.UNKNOWN }
        val found = browse(lost.map { it.first })
        return Outcome(given + found, lost.map { it.first.device.id }.toSet() - found.keys)
    }

    /**
     * Where [session]'s Portal is right now, by its proof: at the saved address or at another one. Null when nobody
     * proves to be it. A Portal that has removed this phone can't, and neither can an older Hearthpane.
     */
    suspend fun provenAddress(session: CompanionSession): String? = oneAtATime.withLock {
        val endpoint = session.device.endpoint
        val given = PortalAddress.lan(endpoint) != null
        when {
            session.device.id.startsWith(LEGACY) || !onWifi() || !given && endpoint != PortalAddress.UNKNOWN -> null
            given && ask(session, endpoint) == AddressAnswer.PROVEN -> endpoint
            else -> browse(listOf(session))[session.device.id]
        }
    }

    private val oneAtATime = Mutex()

    private enum class State { FINE, LOST, TAKEN }

    private suspend fun stateOf(session: CompanionSession, all: List<CompanionSession>, unreachable: Set<String>): State {
        val endpoint = session.device.endpoint
        if (endpoint == PortalAddress.UNKNOWN) return State.LOST
        if (PortalAddress.lan(endpoint) == null) return State.FINE
        return when (ask(session, endpoint)) {
            AddressAnswer.PROVEN -> State.FINE
            AddressAnswer.SILENT -> State.LOST
            AddressAnswer.REFUSED -> when {
                all.any { it !== session && ask(it, endpoint) == AddressAnswer.PROVEN } -> State.TAKEN
                session.device.id in unreachable -> State.LOST
                else -> State.FINE
            }
        }
    }

    private suspend fun browse(lost: List<CompanionSession>): Map<String, String> {
        val seen = Seen()
        val asked = mutableSetOf<Pair<String, String>>()
        val found = mutableMapOf<String, String>()
        try {
            discovery.start(onChanged = { seen.portals = it }, onError = { seen.failed = true })
            var waitedMs = 0L
            while (found.size < lost.size && waitedMs < BROWSE_MS && !seen.failed) {
                for (session in lost) for (portal in seen.portals) {
                    val id = session.device.id
                    if (id in found || asked.size >= MAX_ASKED || !sameName(session.device.name, portal.name) ||
                        PortalAddress.lan(portal.endpoint) == null || !asked.add(id to portal.endpoint)) continue
                    if (ask(session, portal.endpoint) == AddressAnswer.PROVEN) found[id] = portal.endpoint
                }
                delay(STEP_MS)
                waitedMs += STEP_MS
            }
        } finally { discovery.stop() }
        return found.toMap()
    }

    private suspend fun ask(session: CompanionSession, endpoint: String): AddressAnswer = withContext(io) {
        withTimeoutOrNull(ANSWER_MS) { client.asksWhereabouts(session, endpoint) } ?: AddressAnswer.SILENT
    }

    /** Written by the network service's own threads. */
    private class Seen {
        @Volatile var portals: List<DiscoveredPortal> = emptyList()
        @Volatile var failed = false
    }

    companion object {
        private const val LEGACY = "legacy:"
        private const val BROWSE_MS = 8_000L
        private const val STEP_MS = 500L
        private const val ANSWER_MS = 4_000L
        private const val MAX_ASKED = 16
        private val NUMBER = Regex(""" \(\d{1,3}\)$""")

        /** Android calls a second "Kitchen" on the network "Kitchen (2)". */
        internal fun sameName(saved: String, seen: String): Boolean =
            saved.trim().replace(NUMBER, "").equals(seen.trim().replace(NUMBER, ""), ignoreCase = true)
    }
}
