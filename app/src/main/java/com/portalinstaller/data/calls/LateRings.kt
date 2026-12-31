/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.portalinstaller.data.calls

/**
 * What of one Portal answer still counts. [missed]: somebody called and has given up, so the phone stays quiet and only says so.
 */
data class WantedMessages(val messages: List<PortalMessage>, val missed: PortalMessage.Ring? = null)

/**
 * A Portal gives up on a ring nobody took after 4 s, but keeps it for the phone for 30 s and doesn't take it back. Its answer
 * tells most of these rings from real ones without comparing two clocks: it hands out the messages first and says after that
 * whether it is in a call, and it is in one for as long as it rings anybody. Pure.
 *
 * In doubt the phone rings. Two late rings can't be told from real ones: when that Portal is in another call by now, and when
 * it asked this phone into a group call that goes on. That needs the Portal to take the ring back.
 */
object LateRings {
    fun sort(result: PollResult): WantedMessages {
        val all = result.messages
        val last = all.indexOfLast { it is PortalMessage.Ring }
        val ring = all.getOrNull(last) as? PortalMessage.Ring ?: return WantedMessages(all)
        val takenBack = all.drop(last + 1).any { it is PortalMessage.End && it.callId == ring.callId }
        val over = result.portalIdle || takenBack
        // A Portal has one call at a time: with a newer ring behind it, an older one is over.
        val kept = all.filterIndexed { i, m -> m !is PortalMessage.Ring || (i == last && !over) }
        return WantedMessages(kept, ring.takeIf { over && !it.move })
    }
}
