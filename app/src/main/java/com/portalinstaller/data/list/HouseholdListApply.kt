/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.portalinstaller.data.list

/**
 * Optimistic view: the last Portal state with this phone's queued changes folded on top, in
 * order. Pure; the Portal's merge rules stay the source of truth once the queue is accepted.
 */
object HouseholdListApply {
    private data class Row(val item: ListItem, val removed: Boolean)

    /** [ghosts] are items removed earlier in this session, so a queued restore can bring them back. */
    fun view(base: List<ListItem>, queue: List<PendingAction>, ghosts: List<ListItem>, device: String): ListView {
        val start = LinkedHashMap<String, Row>()
        ghosts.forEach { start[it.id] = Row(it, removed = true) }
        base.forEach { start[it.id] = Row(it, removed = false) }
        // Changed in place, in here only: a copy for each of 600 changes was slow.
        val rows = LinkedHashMap<String, Row>(start)
        queue.forEach { rows += changes(rows, it, device) }
        val live = rows.values.filterNot { it.removed }.map { it.item }
        val waiting = queue.flatMap { listOfNotNull(it.id ?: it.text?.takeIf { _ -> it.op == ListOp.ADD }?.let(HouseholdListIds::itemId)) + it.ids }.toSet()
        return ListView(sortOpen(live.filterNot { it.done }), sortDone(live.filter { it.done }), waiting)
    }

    fun sortOpen(items: List<ListItem>): List<ListItem> = items.sortedWith(compareBy<ListItem> { it.order }.thenBy { it.addedAt })
    fun sortDone(items: List<ListItem>): List<ListItem> = items.sortedByDescending { it.doneAt ?: 0L }

    /** Order value placing an item between neighbours (null = no neighbour on that side). */
    fun orderBetween(before: Double?, after: Double?): Double = when {
        before == null && after == null -> 0.0
        before == null -> after!! - 1.0
        after == null -> before + 1.0
        else -> (before + after) / 2.0
    }

    /** The rows that [a] changes or adds. */
    private fun changes(rows: Map<String, Row>, a: PendingAction, device: String): Map<String, Row> {
        if (a.op == ListOp.ADD) return add(rows, a, device)
        if (a.op == ListOp.CLEAR_DONE) return a.ids.mapNotNull { id -> rows[id]?.let { id to it.copy(removed = true) } }.toMap()
        val id = a.id ?: return emptyMap()
        val row = rows[id] ?: return emptyMap()
        val item = row.item
        return mapOf(id to when (a.op) {
            ListOp.TICK -> row.copy(item = item.copy(done = true, doneBy = device, doneAt = a.at, updatedAt = a.at))
            ListOp.UNTICK -> row.copy(item = item.copy(done = false, doneBy = null, doneAt = null, updatedAt = a.at))
            ListOp.REMOVE -> row.copy(removed = true)
            ListOp.RESTORE -> row.copy(removed = false)
            ListOp.RENAME -> a.text?.let { row.copy(item = item.copy(text = it, renamedBy = device, renamedAt = a.at, note = null, updatedAt = a.at)) } ?: row
            ListOp.MOVE -> a.order?.let { row.copy(item = item.copy(order = it)) } ?: row
            else -> row
        })
    }

    private fun add(rows: Map<String, Row>, a: PendingAction, device: String): Map<String, Row> {
        val text = a.text ?: return emptyMap()
        val same = rows.values.firstOrNull { !it.removed && HouseholdListIds.norm(it.item.text) == HouseholdListIds.norm(text) }
        if (same != null) {
            if (!same.item.done) return emptyMap()
            return mapOf(same.item.id to same.copy(item = same.item.copy(done = false, doneBy = null, doneAt = null,
                order = orderBetween(null, topOrder(rows)), updatedAt = a.at)))
        }
        val id = a.id ?: HouseholdListIds.itemId(text)
        return mapOf(id to Row(ListItem(id, text, false, orderBetween(null, topOrder(rows)), device, a.at, a.at), removed = false))
    }

    private fun topOrder(rows: Map<String, Row>): Double? =
        rows.values.filter { !it.removed && !it.item.done }.minOfOrNull { it.item.order }
}
