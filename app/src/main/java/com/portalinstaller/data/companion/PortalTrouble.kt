/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.portalinstaller.data.companion

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** What stands between this phone and one paired Portal; every page words the same reason. */
enum class PortalTrouble {
    /** No answer: it is off, or this phone isn't on the home Wi-Fi. */
    AWAY,
    /** The Portal no longer knows this phone (removed there, or unused for a long time). */
    PAIRING_ENDED,
    /** The pairing works, but the Portal holds another household key, or none. */
    KEY_DIFFERS,
    /** An older Hearthpane without this feature. */
    NEEDS_UPDATE;

    /** Only a new pairing puts this right. */
    val pairAgain: Boolean get() = this == PAIRING_ENDED || this == KEY_DIFFERS

    companion object {
        private const val UNAUTHORIZED = 401
        private const val FORBIDDEN = 403
        private const val NOT_FOUND = 404
        private const val UNAVAILABLE = 503

        /**
         * Null: the Portal answered and said no for a reason of its own. A 403 alone is never a lost pairing:
         * `sharing_off`, `refused` and `not_for_this_portal` come from a Portal that knows this phone well.
         */
        fun of(status: Int?, code: String?): PortalTrouble? = when {
            status == null -> AWAY
            status == UNAUTHORIZED || status == FORBIDDEN && code == "unauthorized" -> PAIRING_ENDED
            status == FORBIDDEN && code == "pair_again" -> KEY_DIFFERS
            status == UNAVAILABLE && code == "no_household_key" -> KEY_DIFFERS
            status == NOT_FOUND && code == "not_found" -> NEEDS_UPDATE
            else -> null
        }

        /** For a failed read: anything but an answer from the Portal means it is away. */
        fun of(error: Throwable): PortalTrouble? =
            if (error is CompanionException) of(error.error.status, error.error.code) else AWAY
    }
}

/** The Portals (by device id) that need pairing again. */
data class PortalTroubles(val ended: Set<String> = emptySet(), val otherKey: Set<String> = emptySet()) {
    fun of(id: String): PortalTrouble? = when (id) {
        in ended -> PortalTrouble.PAIRING_ENDED
        in otherKey -> PortalTrouble.KEY_DIFFERS
        else -> null
    }
}

/**
 * Remembers which Portals need pairing again, whichever feature noticed: the doorbell asks every
 * Portal while the app is open, calls and the household key know about the key. A Portal that is
 * merely away changes nothing here.
 */
class PortalTroubleBoard {
    private val mutable = MutableStateFlow(PortalTroubles())
    val state: StateFlow<PortalTroubles> = mutable.asStateFlow()

    /** The Portal accepted this phone's pairing. */
    fun answered(id: String) = mutable.update { it.copy(ended = it.ended - id) }

    /** It also shares this phone's household key: nothing is left to repair (also right after pairing). */
    fun clear(id: String) = mutable.update { PortalTroubles(it.ended - id, it.otherKey - id) }

    fun report(id: String, trouble: PortalTrouble?) = mutable.update {
        when (trouble) {
            PortalTrouble.PAIRING_ENDED -> it.copy(ended = it.ended + id)
            // The pairing itself was accepted, or the Portal wouldn't have looked at the key.
            PortalTrouble.KEY_DIFFERS -> PortalTroubles(it.ended - id, it.otherKey + id)
            PortalTrouble.AWAY, PortalTrouble.NEEDS_UPDATE, null -> it
        }
    }

    companion object {
        /** One per app: the pages and the pollers live apart. */
        val shared = PortalTroubleBoard()
    }
}
