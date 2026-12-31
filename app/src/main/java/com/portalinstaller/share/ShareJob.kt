/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.portalinstaller.share

import com.portalinstaller.data.companion.SharedPhoto
import com.portalinstaller.data.companion.SharingPlan

enum class ShareKind { PHOTOS, NOTE, LINK }

/**
 * Per (room, file) delivery state. Only [CONFIRMED] means "on the Portal": it is set solely from
 * the Portal's acknowledgement (or a later ledger lookup that finds the file), never from bytes sent.
 */
enum class ItemStatus { WAITING, HELD, SENDING, CONFIRMING, CONFIRMED, UNCONFIRMED, FAILED, STOPPED,
    /** Another Portal gets this photo and shares it: this one copies it from there. [ItemState.reason] names that Portal. */
    FOLLOWING,
    /** This photo can't be sent at all (damaged, too large): it was never tried and Retry can't help. */
    UNSENDABLE }

data class ItemState(
    val status: ItemStatus = ItemStatus.WAITING,
    val sentBytes: Long = 0,
    val reason: String? = null,
    /** Where the Portal says it saved the file; used by "Check again". */
    val portalPath: String? = null,
    /** The Portal's own word for a note/link: shown, opening, note, dismissed, cleared, canceled. */
    val remoteState: String? = null,
    /** While it follows: the id of the Portal it is copied from. */
    val source: String? = null,
)

/** [fixedName]: the name belongs to this one photo, so it is never sent under a second one. */
data class ShareItem(val id: String, val name: String, val bytes: Long, val fixedName: Boolean = false) {
    /** [name] for the person, without the 32 characters that make it unique. */
    val label: String get() = if (fixedName) name.replace(MARK, "") else name

    private companion object { val MARK = Regex("-[0-9a-f]{32}(?=\\.jpg$)") }
}
data class ShareLink(val url: String, val title: String?)

data class ShareSummary(
    val total: Int, val confirmed: Int, val failed: Int, val unconfirmed: Int, val stopped: Int,
    val active: Boolean, val held: Boolean, val following: Int = 0,
) {
    val done: Boolean get() = !active && !held && following == 0
    val allConfirmed: Boolean get() = total > 0 && confirmed == total
}

data class ShareJob(
    val id: String,
    val kind: ShareKind,
    val from: String,
    val createdAt: Long,
    val rooms: List<ShareRoom>,
    val items: List<ShareItem>,
    val text: String? = null,
    val link: ShareLink? = null,
    val states: Map<String, ItemState> = emptyMap(),
    val cancelled: Boolean = false,
    val notified: Boolean = false,
    /** Photos (item ids) that may also reach a Portal from another one: they share their album and it had no such name. */
    val shared: Set<String> = emptySet(),
) {
    fun state(roomId: String, itemId: String): ItemState = states[key(roomId, itemId)] ?: ItemState()

    fun with(roomId: String, itemId: String, state: ItemState): ShareJob =
        copy(states = states + (key(roomId, itemId) to state))

    /** Marks the items named in [reasons] (item id to reason) in every room, before anything is sent. */
    fun withUnsendable(reasons: Map<String, String>): ShareJob = mapStates { _, item, s ->
        reasons[item.id]?.let { ItemState(ItemStatus.UNSENDABLE, reason = it) } ?: s
    }

    /** Each photo that can't be sent, once, however many rooms it was meant for. */
    fun unsendable(): List<Pair<ShareItem, String>> =
        cells().filter { it.third.status == ItemStatus.UNSENDABLE }.distinctBy { it.second.id }.map { it.second to it.third.reason.orEmpty() }

    private fun mapStates(change: (ShareRoom, ShareItem, ItemState) -> ItemState): ShareJob =
        copy(states = rooms.flatMap { room -> items.map { item ->
            key(room.id, item.id) to change(room, item, state(room.id, item.id))
        } }.toMap())

    fun cells(): List<Triple<ShareRoom, ShareItem, ItemState>> =
        rooms.flatMap { room -> items.map { item -> Triple(room, item, state(room.id, item.id)) } }

    fun summary(): ShareSummary {
        val all = cells().map { it.third.status }
        return ShareSummary(
            total = all.size,
            confirmed = all.count { it == ItemStatus.CONFIRMED },
            failed = all.count { it == ItemStatus.FAILED },
            unconfirmed = all.count { it == ItemStatus.UNCONFIRMED },
            stopped = all.count { it == ItemStatus.STOPPED },
            active = all.any { it in ACTIVE },
            held = all.any { it == ItemStatus.HELD },
            following = all.count { it == ItemStatus.FOLLOWING },
        )
    }

    fun roomSummary(roomId: String): Pair<Int, Int> {
        val mine = items.map { state(roomId, it.id).status }
        return mine.count { it == ItemStatus.CONFIRMED } to mine.size
    }

    /** Files "Retry" would resend: only those that did not arrive. Confirmed files are never resent. */
    fun retryCount(): Int = cells().count { it.third.status in RETRYABLE }

    fun retryFailed(): ShareJob = mapStates { _, _, s ->
        if (s.status in RETRYABLE) ItemState() else s
    }.copy(cancelled = false, notified = false)

    fun stop(): ShareJob = mapStates { _, _, s ->
        when (s.status) {
            ItemStatus.WAITING, ItemStatus.HELD -> ItemState(ItemStatus.STOPPED, reason = "Not sent. You stopped sending.")
            ItemStatus.FOLLOWING -> ItemState(ItemStatus.STOPPED, reason = "Not sent. It may still come from ${s.reason ?: "another Portal"}.")
            else -> s
        }
    }

    /** Lets every member of [plan] but the first copy the photos that no chosen Portal has yet. */
    fun follow(plan: SharingPlan): ShareJob {
        if (!plan.on) return this
        val job = copy(shared = shared + items.filter { plan.isNew(it.name) || mayHaveComeMeanwhile(it.id) }.map { it.id })
        val lead = rooms.firstOrNull { it.id == plan.members.firstOrNull() } ?: return job
        val following = items.filter { item ->
            plan.isNew(item.name) && plan.members.all { state(it, item.id).status in OPEN } &&
                rooms.none { state(it.id, item.id).status in UNDER_WAY }
        }.map { it.id }.toSet()
        return job.mapStates { room, item, s ->
            if (item.id in following && room.id != lead.id && room.id in plan.members)
                ItemState(ItemStatus.FOLLOWING, reason = lead.name, source = lead.id) else s
        }
    }

    /** One Portal waited, because it was off, while another got the photo and could share it. */
    private fun mayHaveComeMeanwhile(itemId: String): Boolean = rooms.map { state(it.id, itemId).status }
        .let { ItemStatus.HELD in it && ItemStatus.CONFIRMED in it }
    fun mayHaveComeMeanwhile(): Boolean = items.any { mayHaveComeMeanwhile(it.id) }

    /** The photos some Portal still has to get, each counted once. */
    fun bytesToSend(): Long = items.filter { item -> rooms.any { state(it.id, item.id).status in OPEN } }.sumOf { it.bytes }

    fun following(): List<Pair<ShareRoom, ShareItem>> =
        cells().filter { it.third.status == ItemStatus.FOLLOWING }.map { it.first to it.second }

    /** Every photo that can be sent at all is on [roomId]. */
    fun hasAll(roomId: String): Boolean = items.map { state(roomId, it.id).status }.filter { it != ItemStatus.UNSENDABLE }
        .let { sendable -> sendable.isNotEmpty() && sendable.all { it == ItemStatus.CONFIRMED } }

    /** Changes [roomId]'s photo only while it still follows: something else may have settled it meanwhile. */
    fun settle(roomId: String, itemId: String, result: ItemState): ShareJob =
        if (state(roomId, itemId).status == ItemStatus.FOLLOWING) with(roomId, itemId, result) else this

    /** Some Portal has this photo or is about to get it, so the others can still copy it. */
    fun isComing(itemId: String): Boolean =
        rooms.any { state(it.id, itemId).status.let { s -> s == ItemStatus.CONFIRMED || s in ACTIVE } }

    /** The photo as a Portal confirmed it. */
    fun confirmedAs(item: ShareItem): SharedPhoto? = rooms.map { state(it.id, item.id) }
        .firstOrNull { it.status == ItemStatus.CONFIRMED && it.portalPath != null }
        ?.let { SharedPhoto(it.portalPath.orEmpty().substringAfterLast('/'), item.bytes) }

    /** The photos that still follow and that [roomId] confirmed, as it stored them, by item id. */
    fun confirmedLate(roomId: String): Map<String, SharedPhoto> = following().map { it.second }.distinct().mapNotNull { item ->
        val there = state(roomId, item.id)
        val name = there.portalPath?.substringAfterLast('/')
        if (there.status != ItemStatus.CONFIRMED || name == null) null else item.id to SharedPhoto(name, item.bytes)
    }.toMap()

    /** What to look for on [roomId] before it is sent this photo: another Portal has it, or may have it, and shares it. */
    fun mayHaveCome(roomId: String, item: ShareItem): SharedPhoto? = when {
        // A name that this job made up can't be an old file's.
        item.id !in shared -> confirmedAs(item)?.takeIf { it.name != item.name }
        else -> confirmedAs(item)
            ?: SharedPhoto(item.name, item.bytes).takeIf { rooms.any { it.id != roomId && state(it.id, item.id).status == ItemStatus.UNCONFIRMED } }
    }

    fun cancelWaiting(): ShareJob = stop().copy(cancelled = true, notified = true)

    fun hold(roomId: String, reason: String): ShareJob = mapStates { room, _, s ->
        if (room.id == roomId && s.status == ItemStatus.WAITING) s.copy(status = ItemStatus.HELD, reason = reason) else s
    }

    fun release(roomId: String): ShareJob = mapStates { room, _, s ->
        if (room.id == roomId && s.status == ItemStatus.HELD) ItemState() else s
    }

    /**
     * After the process died mid-transfer, nobody knows whether the Portal saved it. Say so. Photos that weren't begun
     * are held, so that they are sent when the app or Android comes back to them. A note or link isn't: it could open
     * on a Portal long after it was meant to.
     */
    fun recoverAfterRestart(): ShareJob = mapStates { room, _, s ->
        if (s.status == ItemStatus.SENDING || s.status == ItemStatus.CONFIRMING)
            s.copy(status = ItemStatus.UNCONFIRMED, reason = "Portal Toolkit stopped while sending. Check again to see if ${room.name} saved it.")
        else if (kind == ShareKind.PHOTOS && s.status == ItemStatus.WAITING) s.copy(status = ItemStatus.HELD)
        else s
    }

    fun pending(roomId: String): List<ShareItem> = items.filter { state(roomId, it.id).status == ItemStatus.WAITING }
    fun hasHeld(): Boolean = cells().any { it.third.status == ItemStatus.HELD }
    /** Work that goes on by itself later, also after a restart. */
    fun isUnfinished(): Boolean = !cancelled && (hasHeld() || following().isNotEmpty())
    fun hasUnconfirmed(): Boolean = cells().any { it.third.status == ItemStatus.UNCONFIRMED }

    companion object {
        const val DELETED = "Not sent. It was deleted on"
        val ACTIVE = setOf(ItemStatus.WAITING, ItemStatus.SENDING, ItemStatus.CONFIRMING)
        private val OPEN = setOf(ItemStatus.WAITING, ItemStatus.HELD)
        private val UNDER_WAY = setOf(ItemStatus.SENDING, ItemStatus.CONFIRMING, ItemStatus.CONFIRMED, ItemStatus.UNCONFIRMED,
            ItemStatus.FOLLOWING)
        val RETRYABLE = setOf(ItemStatus.FAILED, ItemStatus.STOPPED)
        fun key(roomId: String, itemId: String) = "$roomId|$itemId"
    }
}
