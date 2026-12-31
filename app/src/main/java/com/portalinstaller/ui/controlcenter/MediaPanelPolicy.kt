/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.portalinstaller.ui.controlcenter

import com.portalinstaller.viewmodel.CompanionMusicUiState
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest

/** An older Portal's result can select fallback only for the session that produced it. */
internal fun usesLegacyPlayback(deviceKey: String, music: CompanionMusicUiState): Boolean =
    music.deviceKey == deviceKey && music.unsupported

/** Each second while something plays (its position moves); else only often enough to notice a start. */
internal fun musicRefreshMs(music: CompanionMusicUiState): Long =
    if (music.music?.playback == "playing") MUSIC_PLAYING_MS else MUSIC_QUIET_MS

/** Waits until the music should be read again. Music that starts meanwhile shortens the wait at once. */
@OptIn(ExperimentalCoroutinesApi::class)
internal suspend fun awaitMusicRefresh(state: StateFlow<CompanionMusicUiState>) {
    state.map { musicRefreshMs(it) }.distinctUntilChanged().mapLatest { delay(it) }.first()
}

internal const val MUSIC_PLAYING_MS = 1_000L
internal const val MUSIC_QUIET_MS = 3_000L
