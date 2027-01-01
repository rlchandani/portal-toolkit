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

    /** Things one list can hold, ticked ones included: the Portals' own limit. */
    const val LIST_MAX = 600

    /** New items found no room. [live] and [done]: things on the list now; below the limit it is the removed ones that fill it. */
    fun noRoom(names: List<String>, live: Int, done: Int): String = "The list is full: no room for ${some(names)}. " + when {
        live < LIST_MAX -> "What was removed still takes up room for up to 30 days."
        done > 0 -> "“Clear done” makes room."
        else -> "Remove something to make room."
    }

    /** A Portal before Hearthpane 1.425 doesn't say why it didn't take them. */
    fun notTaken(names: List<String>): String = "Couldn’t add ${some(names)}. The list may be full."

    /** "Rice", "Rice and Tea", "Rice, Tea and 3 more". */
    private fun some(names: List<String>): String =
        if (names.size <= 2) names.joinToString(" and ") else "${names[0]}, ${names[1]} and ${names.size - 2} more"

    private fun changes(n: Int) = if (n == 1) "1 change" else "$n changes"

    private fun portals(names: List<String>): String = when (names.size) {
        1 -> names.single()
        2 -> "both Portals"
        else -> "all ${names.size} Portals"
    }
}
