/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.portalinstaller.data.calls

import com.portalinstaller.data.companion.PortalTrouble

/** How a Portal looks in the phone's Calls list. */
enum class ContactPresence(val label: String, val callable: Boolean) {
    AVAILABLE("Available · rings this room only", true),
    IN_CALL("In a call", false),
    QUIET("Quiet hours · won’t ring", false),
    PHONES_OFF("Doesn’t take calls from phones", false),
    CHECKING("Checking…", false),
    OFFLINE("Offline", false),
    PAIRING_ENDED("Pairing ended", false),
    KEY_DIFFERS("Household key differs", false),
    NEEDS_UPDATE("Needs an update", false);

    /** The Portal answers this phone's polls, so a message can be left there. */
    val answers: Boolean get() = this in setOf(AVAILABLE, IN_CALL, QUIET, PHONES_OFF)
}

/** One paired Portal as a call contact: its session, and what its last poll said. */
data class CallContact(
    val sessionId: String,
    val sessionName: String,
    val portal: PortalInfo? = null,
    val lastOkMs: Long? = null,
    /** Why the last poll failed; null once one works. */
    val trouble: PortalTrouble? = null,
) {
    val name: String get() = portal?.name ?: sessionName
    fun ref(): PortalRef? = portal?.let { PortalRef(sessionId, it.id, it.name) }
}

/** Pure contact-list rules (JVM-tested). */
object CallContacts {
    /** The paired sessions changed: keep what we knew about the ones still paired, in pairing order. */
    fun sync(list: List<CallContact>, sessions: List<Pair<String, String>>): List<CallContact> =
        sessions.map { (id, name) -> list.firstOrNull { it.sessionId == id }?.copy(sessionName = name) ?: CallContact(id, name) }

    fun polled(list: List<CallContact>, sessionId: String, portal: PortalInfo, nowMs: Long): List<CallContact> =
        list.map { if (it.sessionId == sessionId) it.copy(portal = portal, lastOkMs = nowMs, trouble = null) else it }

    /** A Portal that then goes away still needs what it said it needs; [trouble] null = it needs nothing, yet calls don't get through. */
    fun failed(list: List<CallContact>, sessionId: String, trouble: PortalTrouble?): List<CallContact> = list.map {
        val known = it.trouble != null && it.trouble != PortalTrouble.AWAY
        if (it.sessionId != sessionId || known && trouble == PortalTrouble.AWAY) it else it.copy(trouble = trouble ?: PortalTrouble.AWAY)
    }

    fun presence(c: CallContact, nowMs: Long): ContactPresence {
        when (c.trouble) {
            PortalTrouble.PAIRING_ENDED -> return ContactPresence.PAIRING_ENDED
            PortalTrouble.KEY_DIFFERS -> return ContactPresence.KEY_DIFFERS
            PortalTrouble.NEEDS_UPDATE -> return ContactPresence.NEEDS_UPDATE
            PortalTrouble.AWAY, null -> Unit
        }
        val ok = c.lastOkMs ?: return if (c.trouble == null) ContactPresence.CHECKING else ContactPresence.OFFLINE
        val portal = c.portal ?: return ContactPresence.CHECKING
        return when {
            nowMs - ok > PhoneCallTimings.OFFLINE_AFTER_MS -> ContactPresence.OFFLINE
            !portal.acceptsPhones -> ContactPresence.PHONES_OFF
            portal.inCall -> ContactPresence.IN_CALL
            portal.quiet -> ContactPresence.QUIET
            else -> ContactPresence.AVAILABLE
        }
    }

    /** The Portal's id for a session, from its last poll (rings carry only the name). */
    fun portalId(list: List<CallContact>, sessionId: String): String? = list.firstOrNull { it.sessionId == sessionId }?.portal?.id
}
