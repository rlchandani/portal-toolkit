/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.portalinstaller.ui.list

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.portalinstaller.data.list.HouseholdListController
import com.portalinstaller.data.list.HouseholdListUiState
import com.portalinstaller.data.list.ListItem
import com.portalinstaller.data.list.ListView
import com.portalinstaller.data.list.PrefsHouseholdListStore
import com.portalinstaller.ui.theme.PortalTheme
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** How long the page needs to appear and to take in a tick. Prints numbers and fails for none: an emulator is no phone. */
@RunWith(AndroidJUnit4::class)
class HouseholdListSpeedTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private fun list(n: Int, ticked: Int) = HouseholdListUiState(loaded = true, view = ListView(
        (1..n).filter { it != ticked }.map { ListItem("h$it", "Thing $it", false, it.toDouble(), "Kitchen", 1_000L, 1_000L) }, emptyList(), emptySet()))

    @Test fun measure() {
        val scope = MainScope()
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val controller = HouseholdListController(scope, { emptyList() }, PrefsHouseholdListStore(instrumentation.targetContext), { "Phone" })
        var state by mutableStateOf(HouseholdListUiState())
        compose.setContent { PortalTheme(darkTheme = true) { HouseholdListContent(state, controller) } }
        val said = StringBuilder()
        // the small one first: it also warms up
        for (n in listOf(20, 20, 600, 900)) {
            compose.runOnIdle { state = HouseholdListUiState() }
            compose.waitForIdle()
            val appears = timed { state = list(n, ticked = 0) }
            val ticks = (1..9).map { i -> timed { state = list(n, ticked = i) } }.sorted()
            said.append("household list, $n things: appears in $appears ms, a tick takes ${ticks[4]} ms, slowest ${ticks.last()} ms\n")
        }
        instrumentation.sendStatus(0, Bundle().apply { putString("speed", said.toString()) })
        android.util.Log.i("HouseholdListSpeed", said.toString())
        scope.cancel()
    }

    private fun timed(change: () -> Unit): Long {
        val start = System.nanoTime()
        compose.runOnUiThread(change)
        compose.waitForIdle()
        return (System.nanoTime() - start) / 1_000_000
    }
}
