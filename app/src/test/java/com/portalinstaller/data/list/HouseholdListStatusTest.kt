/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.portalinstaller.data.list

import org.junit.Assert.assertEquals
import org.junit.Test

class HouseholdListStatusTest {
    private fun line(reached: List<String>, unreached: List<String> = emptyList(), pending: Int = 0,
                     network: NetworkKind = NetworkKind.WIFI) =
        HouseholdListStatus.line(reached, unreached, pending, network)

    @Test fun upToDateCopy() {
        assertEquals("Up to date with both Portals", line(listOf("Family Area", "Living Area")).text)
        assertEquals("Up to date with Family Area", line(listOf("Family Area")).text)
        assertEquals("Up to date with all 3 Portals", line(listOf("A", "B", "C")).text)
        assertEquals(StatusKind.OK, line(listOf("Family Area")).kind)
    }

    @Test fun partialCopy() {
        val s = line(listOf("Family Area"), listOf("Living Area"))
        assertEquals("Up to date with Family Area. Living Area is offline and will catch up.", s.text)
        assertEquals(StatusKind.PARTIAL, s.kind)
    }

    @Test fun awayAndOfflineCopy() {
        assertEquals("Away from home. 2 changes waiting to send.", line(emptyList(), listOf("Family Area"), 2, NetworkKind.OTHER).text)
        assertEquals("Away from home. 1 change waiting to send.", line(emptyList(), listOf("Family Area"), 1, NetworkKind.WIFI).text)
        assertEquals("Away from home. The list may be out of date.", line(emptyList(), listOf("Family Area"), 0, NetworkKind.OTHER).text)
        assertEquals(StatusKind.AWAY, line(emptyList(), listOf("Family Area"), 0, NetworkKind.OTHER).kind)
        val none = line(emptyList(), listOf("Family Area"), 3, NetworkKind.NONE)
        assertEquals("No connection", none.text)
        assertEquals(StatusKind.OFFLINE, none.kind)
    }

    @Test fun anEndedPairingIsNotAwayFromHome() {
        val lost = HouseholdListStatus.line(emptyList(), listOf("Den"), 2, NetworkKind.WIFI, ended = listOf("Kitchen"))
        assertEquals(StatusKind.PAIRING_ENDED, lost.kind)
        assertEquals("Pairing ended. 2 changes waiting to send.", lost.text)
        assertEquals("Up to date with Den. Kitchen needs pairing again.",
            HouseholdListStatus.line(listOf("Den"), emptyList(), 0, NetworkKind.WIFI, ended = listOf("Kitchen")).text)
        assertEquals("Up to date with Den. Hall is offline and will catch up. Kitchen needs pairing again.",
            HouseholdListStatus.line(listOf("Den"), listOf("Hall"), 0, NetworkKind.WIFI, ended = listOf("Kitchen")).text)
    }

    @Test fun noPortalsPaired() {
        assertEquals("Pair a Portal to share the list", line(emptyList()).text)
    }

    @Test fun sentSnackCopy() {
        assertEquals("Sent 2 changes to both Portals.", HouseholdListStatus.sent(2, listOf("Family Area", "Living Area")))
        assertEquals("Sent 1 change to Family Area.", HouseholdListStatus.sent(1, listOf("Family Area")))
    }

    @Test fun aFullListNamesEverythingAndWhatMakesRoom() {
        val full = HouseholdListStatus.LIST_MAX
        fun said(live: Int, done: Int, names: List<String> = listOf("Milk"), known: Boolean = true) =
            HouseholdListStatus.noRoom(NoRoom(names, known, full), live, done)
        assertEquals("The list is full: no room for Milk. “Clear done” usually makes room.", said(full, 3))
        assertEquals("The list is full: no room for Milk and Tea. Remove something to make room.", said(full, 0, listOf("Milk", "Tea")))
        assertEquals("There was no room for Milk, Tea, Rice and Eggs. There may be some now.", said(full - 1, 0, listOf("Milk", "Tea", "Rice", "Eggs")))
        assertEquals("one cleared thing is no place for two", "The list is full: no room for Milk and Tea. Remove something to make room.",
            said(full, 1, listOf("Milk", "Tea")))
        assertEquals("clearing would not help here", "The list is full: no room for Milk. What was removed still takes up room for up to 30 days.",
            HouseholdListStatus.noRoom(NoRoom(listOf("Milk"), true, 20), 20, 3))
        assertEquals("Couldn’t add Milk. The list may be full.", said(full, 3, known = false))
    }

    @Test fun whatFoundNoRoomSurvivesARestart() {
        val n = NoRoom(listOf("Milk", "Tea"), true, 600)
        assertEquals(n, NoRoomCodec.decode(NoRoomCodec.encode(n)))
        assertEquals(null, NoRoomCodec.decode("nonsense"))
        assertEquals(listOf("Milk", "Tea", "Rice"), n.and(NoRoom(listOf("milk", "Rice"), false, 10)).names)
    }
}
