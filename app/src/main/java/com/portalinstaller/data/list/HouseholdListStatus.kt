/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.portalinstaller.data.list

enum class StatusKind { OK, PARTIAL, AWAY, OFFLINE, UNPAIRED, PAIRING_ENDED }

data class StatusLine(val kind: StatusKind, val text: String) {
    val warning: Boolean get() = kind == StatusKind.AWAY || kind == StatusKind.OFFLINE || kind == StatusKind.PAIRING_ENDED
}

/** The List screen's status line and the "sent" snackbar, from the last sync pass. */
object HouseholdListStatus {
    /** [ended]: Portals that answered, but no longer know this phone. */
    fun line(reached: List<String>, unreached: List<String>, pending: Int, network: NetworkKind,
             ended: List<String> = emptyList()): StatusLine = when {
        reached.isEmpty() && ended.isNotEmpty() -> StatusLine(StatusKind.PAIRING_ENDED,
            if (pending > 0) "Pairing ended. ${changes(pending)} waiting to send." else "Pairing ended. The list may be out of date.")
        reached.isEmpty() && unreached.isEmpty() -> StatusLine(StatusKind.UNPAIRED, "Pair a Portal to share the list")
        reached.isEmpty() && network == NetworkKind.NONE -> StatusLine(StatusKind.OFFLINE, "No connection")
        reached.isEmpty() -> StatusLine(StatusKind.AWAY,
            if (pending > 0) "Away from home. ${changes(pending)} waiting to send." else "Away from home. The list may be out of date.")
        unreached.isEmpty() && ended.isEmpty() -> StatusLine(StatusKind.OK, "Up to date with ${portals(reached)}")
        else -> StatusLine(StatusKind.PARTIAL, listOfNotNull("Up to date with ${portals(reached)}.",
            unreached.takeIf { it.isNotEmpty() }?.let { "${it.joinToString(" and ")} ${if (it.size > 1) "are" else "is"} offline and will catch up." },
            ended.takeIf { it.isNotEmpty() }?.let { "${it.joinToString(" and ")} ${if (it.size > 1) "need" else "needs"} pairing again." })
            .joinToString(" "))
    }

    fun sent(count: Int, reached: List<String>): String = "Sent ${changes(count)} to ${portals(reached)}."

    fun turnedBack(count: Int): String = "${changes(count)} couldn’t be saved on the Portals. Try again."

    /** Things one list can hold, ticked ones included: the Portals' own limit. */
    const val LIST_MAX = 600

    /**
     * Names everything that found no room, and what helps as the list is now. Never a promise: how much of the room removed things
     * still take for 30 days is known to the Portals only.
     */
    fun noRoom(n: NoRoom, live: Int, done: Int): String {
        val names = all(n.names)
        return when {
            !n.full -> "Couldn’t add $names. The list may be full."
            live < n.listed -> "There was no room for $names. There may be some now."
            live < LIST_MAX -> "The list is full: no room for $names. What was removed still takes up room for up to 30 days."
            done > 0 && live - done + n.names.size <= LIST_MAX -> "The list is full: no room for $names. “Clear done” usually makes room."
            else -> "The list is full: no room for $names. Remove something to make room."
        }
    }

    /** "Rice", "Rice and Tea", "Rice, Tea and Milk". */
    private fun all(names: List<String>): String =
        if (names.size < 2) names.joinToString() else names.dropLast(1).joinToString() + " and " + names.last()

    private fun changes(n: Int) = if (n == 1) "1 change" else "$n changes"

    private fun portals(names: List<String>): String = when (names.size) {
        1 -> names.single()
        2 -> "both Portals"
        else -> "all ${names.size} Portals"
    }
}
