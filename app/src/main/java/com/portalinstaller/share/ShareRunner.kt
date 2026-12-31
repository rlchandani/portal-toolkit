/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.portalinstaller.share

import com.portalinstaller.data.companion.SharedAlbum
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

interface ShareEvents {
    /** Some files are waiting for a room the phone can't reach; schedule a later attempt. */
    fun held(job: ShareJob)
    /** Portals copy photos from another one; the phone still has to see them arrive, even when the app is closed. */
    fun following(job: ShareJob) {}
    /** Every file reached a final state (confirmed, failed, not confirmed or stopped). */
    fun finished(job: ShareJob)
}

/**
 * Runs share jobs: one FIFO lane per room, files one at a time, every transition published as a
 * new immutable [ShareJob]. Persisted on each state change except progress ticks.
 */
class ShareRunner(
    private val transport: ShareTransport,
    private val scope: CoroutineScope,
    private val persist: (List<ShareJob>) -> Unit,
    private val events: ShareEvents,
    initial: List<ShareJob> = emptyList(),
    private val maxJobs: Int = 20,
) {
    private val state = MutableStateFlow(initial.map { it.recoverAfterRestart() })
    val jobs: StateFlow<List<ShareJob>> = state.asStateFlow()
    private val lanes = mutableMapOf<String, Mutex>()
    private val watches = mutableMapOf<String, Mutex>()

    fun job(id: String): ShareJob? = state.value.firstOrNull { it.id == id }

    fun start(job: ShareJob): Job {
        state.update { (listOf(job) + it.filterNot { old -> old.id == job.id }).take(maxJobs) }
        save()
        return run(job.id)
    }

    fun retryFailed(id: String): Job { change(id) { it.retryFailed() }; save(); return run(id) }

    fun stop(id: String) { change(id) { it.stop() }; save(); finishIfDone(id) }

    fun cancelWaiting(id: String) { change(id) { it.cancelWaiting() }; save() }

    fun dismiss(id: String) { state.update { list -> list.filterNot { it.id == id } }; save() }

    fun markNotified(id: String) { change(id) { it.copy(notified = true) }; save() }

    fun update(id: String, transform: (ShareJob) -> ShareJob) { change(id, transform); save() }

    /**
     * Re-tries rooms that were unreachable and looks after photos that follow from another Portal. Called by the
     * network-gated job and on app start.
     */
    fun resumeHeld(): Job {
        val ids = state.value.filter { it.isUnfinished() }.map { it.id }
        val runs = ids.map { run(it) }
        return scope.launch { runs.joinAll() }
    }

    /** Asks each Portal about files that were sent but never acknowledged. */
    fun checkAgain(id: String): Job = scope.launch {
        val job = job(id) ?: return@launch
        job.cells().filter { it.third.status == ItemStatus.UNCONFIRMED }.forEach { (room, item, s) ->
            val result = transport.check(room.id, job, item, s)
            change(id) { it.with(room.id, item.id, result) }
        }
        save(); finishIfDone(id)
    }

    private fun run(id: String): Job = scope.launch {
        val job = job(id) ?: return@launch
        planSharing(job)
        // Before anything is sent: the app may not live to see the end of it.
        job(id)?.takeIf { it.following().isNotEmpty() }?.let { events.following(it) }
        job.rooms.map { room -> launch { runRoom(id, room) } }.joinAll()
        // What the first Portal didn't take can't be copied from it.
        sendInstead(id, orphans(id))
        runWaitingRooms(id)
        reportHeld(id)
        val sent = job(id) ?: return@launch
        if (sent.following().isNotEmpty()) {
            val late = watchFollowing(id)
            if (runWaitingRooms(id)) reportHeld(id)
            rememberFailure(id, late)
        }
        finishIfDone(id)
    }

    /** Sends what waits; false when nothing did. */
    private suspend fun runWaitingRooms(id: String): Boolean {
        val rooms = job(id)?.let { job -> job.rooms.filter { job.pending(it.id).isNotEmpty() } }.orEmpty()
        coroutineScope { rooms.forEach { room -> launch { runRoom(id, room) } } }
        return rooms.isNotEmpty()
    }

    /** Photos that follow although no Portal has them or is about to get them. */
    private fun orphans(id: String): List<Pair<ShareRoom, ShareItem>> =
        job(id)?.let { job -> job.following().filterNot { (_, item) -> job.isComing(item.id) } }.orEmpty()

    private fun reportHeld(id: String) {
        val job = job(id) ?: return
        if (job.hasHeld() && !job.cancelled) events.held(job)
    }

    /** Portals that share their album need each photo from this phone only once. */
    private suspend fun planSharing(job: ShareJob) {
        val open = job.hasHeld() || job.following().isEmpty() && job.rooms.any { job.pending(it.id).isNotEmpty() }
        if (job.kind != ShareKind.PHOTOS || job.rooms.size < 2 || job.cancelled || !open) return
        val plan = transport.sharing(job)
        if (!plan.on) return
        change(job.id) { it.follow(plan) }
        save()
    }

    /**
     * Until every photo that follows is on its Portal. One that nobody has to copy from any more, or that doesn't come,
     * waits to be sent by this phone when this returns. Answers which ones didn't come.
     */
    private suspend fun watchFollowing(id: String): List<Late> {
        val watch = synchronized(watches) { watches.getOrPut(id) { Mutex() } }
        return watch.withLock { awaitFollowing(id) }
    }

    private suspend fun awaitFollowing(id: String): List<Late> {
        var quietMs = 0L
        while (true) {
            sendInstead(id, orphans(id))
            val job = job(id) ?: return emptyList()
            val following = job.following()
            if (following.isEmpty()) return emptyList()
            val news = following.groupBy({ it.first }, { it.second }).map { (room, items) -> takeArrived(job, room, items) }
            quietMs = if (true in news || job.summary().active) 0 else quietMs + SharedAlbum.POLL_MS
            if (quietMs > SharedAlbum.PATIENCE_MS) {
                dropDeleted(id)
                val now = job(id) ?: return emptyList()
                val late = now.following()
                sendInstead(id, late)
                return late.mapNotNull { (room, item) -> now.state(room.id, item.id).source?.let { Late(it, room.id, item.id) } }
            }
            delay(SharedAlbum.POLL_MS)
        }
    }

    /** A photo deleted on a Portal that had it isn't sent to the others: they would give it back. */
    private suspend fun dropDeleted(id: String) {
        for (room in job(id)?.rooms.orEmpty()) {
            val had = job(id)?.confirmedLate(room.id).orEmpty()
            if (had.isEmpty()) continue
            val gone = transport.deleted(room.id, had)
            if (gone.isEmpty()) continue
            val dropped = ItemState(ItemStatus.STOPPED, reason = "${ShareJob.DELETED} ${room.name}.")
            change(id) { now -> now.following().filter { it.second.id in gone }.fold(now) { acc, (to, item) -> acc.settle(to.id, item.id, dropped) } }
            save()
        }
    }

    private data class Late(val source: String, val roomId: String, val itemId: String)

    /**
     * Only Portals the phone does reach count: one that is off says nothing about the way between them. One that holds
     * the same photo under another name never copies it and counts all the same; that costs a day of direct sending.
     */
    private suspend fun rememberFailure(id: String, late: List<Late>) {
        val job = job(id) ?: return
        late.filter { job.state(it.roomId, it.itemId).status in setOf(ItemStatus.CONFIRMED, ItemStatus.UNCONFIRMED) }
            .map { setOf(it.source, it.roomId) }.distinct().forEach { transport.sharingFailed(it) }
    }

    private suspend fun takeArrived(job: ShareJob, room: ShareRoom, items: List<ShareItem>): Boolean {
        val expected = items.mapNotNull { item -> job.confirmedAs(item)?.let { item.id to it } }.toMap()
        if (expected.isEmpty()) return false
        val arrived = transport.arrived(room.id, job, expected)
        if (arrived.isEmpty()) return false
        change(job.id) { now -> arrived.entries.fold(now) { acc, (itemId, state) -> acc.settle(room.id, itemId, state) } }
        save()
        return true
    }

    private fun sendInstead(id: String, photos: List<Pair<ShareRoom, ShareItem>>) {
        if (photos.isEmpty()) return
        change(id) { now -> photos.fold(now) { acc, (room, item) -> acc.settle(room.id, item.id, ItemState()) } }
        save()
    }

    private suspend fun runRoom(id: String, room: ShareRoom) {
        val lane = synchronized(lanes) { lanes.getOrPut(room.id) { Mutex() } }
        lane.withLock {
            val job = job(id) ?: return
            if (job.cancelled) return
            change(id) { it.release(room.id) }
            if (job(id)?.pending(room.id).isNullOrEmpty()) return
            when (val reach = transport.reach(room.id, job.kind)) {
                is Reach.Held -> { change(id) { it.hold(room.id, reach.reason) }; save(); return }
                is Reach.Refused -> {
                    change(id) { j -> j.pending(room.id).fold(j) { acc, item ->
                        acc.with(room.id, item.id, ItemState(ItemStatus.FAILED, reason = reach.reason)) } }
                    save(); return
                }
                Reach.Ready -> Unit
            }
            for (item in job(id)?.pending(room.id).orEmpty()) {
                val current = job(id) ?: return
                if (current.cancelled || current.state(room.id, item.id).status != ItemStatus.WAITING) continue
                change(id) { it.with(room.id, item.id, ItemState(ItemStatus.SENDING)) }
                save() // if the app dies now, the photo may be there: it must not be sent again under another name
                var shownPercent = -1L
                val result = if (current.kind == ShareKind.PHOTOS) transport.photo(room.id, current, item) { bytes ->
                    // Publish whole-percent steps only; transports report every buffer.
                    val percent = if (item.bytes <= 0) 100 else bytes * 100 / item.bytes
                    if (percent != shownPercent) {
                        shownPercent = percent
                        val status = if (bytes >= item.bytes) ItemStatus.CONFIRMING else ItemStatus.SENDING
                        change(id) { it.with(room.id, item.id, ItemState(status, bytes)) }
                    }
                } else transport.message(room.id, current)
                change(id) { it.with(room.id, item.id, result) }
                save()
            }
        }
    }

    private fun finishIfDone(id: String) {
        val job = job(id) ?: return
        if (job.notified || !job.summary().done || job.cancelled) return
        change(id) { it.copy(notified = true) }
        save()
        events.finished(job(id) ?: return)
    }

    private fun change(id: String, transform: (ShareJob) -> ShareJob) =
        state.update { list -> list.map { if (it.id == id) transform(it) else it } }

    private fun save() = persist(state.value)
}
