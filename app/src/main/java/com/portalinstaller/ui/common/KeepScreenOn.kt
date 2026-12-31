/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.portalinstaller.ui.common

import android.view.View
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.platform.LocalView
import java.util.WeakHashMap

/**
 * The phone's screen stays on for as long as this is composed (and its window is visible), and
 * sleeps as usual everywhere else. Several may be on screen at once, such as two live cameras or
 * a page fading out while the next one appears: the last one to leave lets the screen sleep.
 */
@Composable
internal fun KeepScreenOn() {
    val view = LocalView.current
    DisposableEffect(view) {
        screenHolds.hold(view)
        onDispose { screenHolds.release(view) }
    }
}

private val screenHolds = HoldCounts<View> { view, on -> view.keepScreenOn = on }

/** Counts holds per key and calls [set] only for the first and the last one. Main thread only. */
internal class HoldCounts<K : Any>(private val set: (K, Boolean) -> Unit) {
    private val counts = WeakHashMap<K, Int>()

    fun hold(key: K) {
        val before = counts[key] ?: 0
        counts[key] = before + 1
        if (before == 0) set(key, true)
    }

    fun release(key: K) {
        val before = counts[key] ?: return
        if (before > 1) counts[key] = before - 1 else {
            counts.remove(key)
            set(key, false)
        }
    }
}
