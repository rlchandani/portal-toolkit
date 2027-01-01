/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.portalinstaller.data.list

import com.portalinstaller.data.companion.CompanionClient
import com.portalinstaller.data.companion.CompanionDevice
import com.portalinstaller.data.companion.PortalTrouble
import com.portalinstaller.data.companion.CompanionException
import com.portalinstaller.data.companion.CompanionSession
import java.io.IOException
import kotlinx.coroutines.CancellationException
import org.json.JSONArray
import org.json.JSONObject

/** One paired Portal's /remote/list endpoint. */
interface ListPortal {
    val device: CompanionDevice
    val name: String get() = device.name
    suspend fun get(): JSONObject
    suspend fun post(body: JSONObject): JSONObject
}

/** The real endpoint over the paired companion session. */
class CompanionListPortal(private val client: CompanionClient, private val session: CompanionSession) : ListPortal {
    override val device: CompanionDevice get() = session.device
    override suspend fun get(): JSONObject = client.get(session, ROUTE)
    override suspend fun post(body: JSONObject): JSONObject = client.post(session, ROUTE, body)

    companion object { const val ROUTE = "list" }
}

data class SyncOutcome(
    val snapshot: ListSnapshot?,
    /** Queued actions a Portal accepted; safe to drop. */
    val acked: Set<String>,
    /** Queued actions a Portal refused as malformed; dropped so they cannot wedge the queue. */
    val dropped: Set<String>,
    val reached: List<String>,
    val unreached: List<String>,
    /** Portals that ended this phone's pairing: they won't catch up by themselves. */
    val ended: List<CompanionDevice> = emptyList(),
    /** New items that no Portal took, FULL or INVALID. They are in [acked] too: sending them again would not help. */
    val refused: Map<String, ActionStatus> = emptyMap(),
)

/**
 * One sync pass: sends the whole queue (in chunks) to every paired Portal, or just reads when
 * the queue is empty. Posting to each Portal is safe because actions are idempotent; the Portals
 * also sync with each other, so one acceptance is enough to drop an action from the queue.
 */
object HouseholdListSync {
    suspend fun run(portals: List<ListPortal>, queue: List<PendingAction>, device: String, expectedRevision: String?): SyncOutcome {
        val lists = mutableListOf<Offer>()
        val acked = HashSet<String>(); val dropped = HashSet<String>()
        val reached = mutableListOf<String>(); val unreached = mutableListOf<String>()
        val ended = mutableListOf<CompanionDevice>()
        val answers = HashMap<String, Set<ActionStatus>>()
        for (portal in portals) {
            var answered: JSONObject? = null
            val mine = HashMap<String, ActionStatus>()
            try {
                val last = send(portal, queue, device, expectedRevision, acked, dropped, mine) { answered = it } ?: portal.get()
                HouseholdListParser.snapshot(last)?.let { lists += Offer(it, queue.size - mine.values.count { s -> !isRefusal(s) }, halfway = false) }
                reached += portal.name
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: IOException) {
                // It may have taken the first parts before it went away.
                answered?.let(HouseholdListParser::snapshot)?.let { lists += Offer(it, queue.size - mine.values.count { s -> !isRefusal(s) }, halfway = true) }
                if (PortalTrouble.of(error) == PortalTrouble.PAIRING_ENDED) ended += portal.device else unreached += portal.name
            } finally {
                // Also what it refused before it went away: that has left the queue too.
                mine.forEach { (aid, status) -> answers[aid] = answers[aid].orEmpty() + status }
            }
        }
        // What a Portal took leaves the queue, so the list that is shown has to be the one that has the most of it.
        return SyncOutcome(lists.minWithOrNull(compareBy<Offer>({ it.notTaken }, { it.halfway }))?.list, acked, dropped - acked, reached, unreached, ended, refused(queue, answers))
    }

    /** One Portal's list after this pass. [notTaken]: changes of the queue that it refused or never answered. */
    private data class Offer(val list: ListSnapshot, val notTaken: Int, val halfway: Boolean)

    private fun isRefusal(status: ActionStatus) = status == ActionStatus.FULL || status == ActionStatus.INVALID

    private fun refused(queue: List<PendingAction>, answers: Map<String, Set<ActionStatus>>): Map<String, ActionStatus> =
        queue.filter { it.op == ListOp.ADD }.mapNotNull { add ->
            val all = answers[add.aid].orEmpty()
            when {
                all.isEmpty() || all.any { !isRefusal(it) } -> null
                ActionStatus.FULL in all -> add.aid to ActionStatus.FULL
                else -> add.aid to ActionStatus.INVALID
            }
        }.toMap()

    private suspend fun send(portal: ListPortal, queue: List<PendingAction>, device: String, expected: String?,
                             acked: MutableSet<String>, dropped: MutableSet<String>,
                             answers: MutableMap<String, ActionStatus>, onAnswer: (JSONObject) -> Unit): JSONObject? {
        var last: JSONObject? = null
        for (chunk in HouseholdListQueue.chunks(queue)) {
            val body = JSONObject().put("device", device).put("actions", JSONArray(chunk.map(HouseholdListQueue::wire)))
            expected?.let { body.put("expectedRevision", it) }
            try {
                val response = portal.post(body)
                if (response.has("results")) acked += chunk.map { it.aid }
                answers += HouseholdListParser.results(response)
                last = response
                onAnswer(response)
            } catch (error: CompanionException) {
                if (error.error.status !in REJECTED) throw error
                dropped += chunk.map { it.aid }
                chunk.forEach { answers[it.aid] = ActionStatus.INVALID }
            }
        }
        return last
    }

    private val REJECTED = setOf(400, 413)
}
