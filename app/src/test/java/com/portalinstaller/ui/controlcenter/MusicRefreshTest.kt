/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.portalinstaller.ui.controlcenter

import com.portalinstaller.data.companion.CompanionMusic
import com.portalinstaller.viewmodel.CompanionMusicUiState
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

/** How often Home and Remote read the music: often while it plays, seldom while it doesn't. */
@OptIn(ExperimentalCoroutinesApi::class)
class MusicRefreshTest {
    private fun music(playback: String) = CompanionMusicUiState("a:1", connected = true, fresh = true,
        music = CompanionMusic.fromJson(JSONObject("""
            {"schemaVersion":1,"sourceRevision":3,"sourceId":"ma:room","connection":"ready","playback":"$playback",
            "pending":null,"lastCommand":null,"audioOwnedByOther":false,"controlPlayerId":null,"queueId":null,
            "track":null,"positionMs":null,"capabilities":{"play":true,"pause":true,"next":false,"previous":false,
            "seek":false,"queue":false,"lyrics":false,"rooms":false,"volume":false,"selectPlayer":false},
            "queue":[],"rooms":[],"lyrics":[]}
        """.trimIndent())))

    private fun readsInAMinute(state: CompanionMusicUiState): Int {
        var reads = 0
        runTest {
            val flow = MutableStateFlow(state)
            backgroundScope.launch { while (true) { reads++; awaitMusicRefresh(flow) } }
            advanceTimeBy(60_000)
        }
        return reads
    }

    @Test fun readsPerMinute() {
        assertEquals(60, readsInAMinute(music("playing")))
        listOf("paused", "stopped", "idle").forEach { assertEquals(it, 20, readsInAMinute(music(it))) }
        assertEquals("nothing known yet", 20, readsInAMinute(CompanionMusicUiState("a:1", connected = true)))
    }

    @Test fun musicStartedFromThePhoneIsFollowedWithoutWaitingOutTheSlowTurn() = runTest {
        val flow = MutableStateFlow(music("paused"))
        var reads = 0
        backgroundScope.launch { while (true) { reads++; awaitMusicRefresh(flow) } }
        advanceTimeBy(500)
        flow.value = music("playing") // the command's own readback said so
        advanceTimeBy(1_001)
        assertEquals(2, reads)
    }

    @Test fun otherChangesDoNotRestartTheWait() = runTest {
        val flow = MutableStateFlow(music("paused"))
        var reads = 0
        backgroundScope.launch { while (true) { reads++; awaitMusicRefresh(flow) } }
        repeat(5) {
            advanceTimeBy(600)
            flow.value = flow.value.copy(reading = !flow.value.reading)
        }
        advanceTimeBy(1)
        assertEquals(2, reads)
    }
}
