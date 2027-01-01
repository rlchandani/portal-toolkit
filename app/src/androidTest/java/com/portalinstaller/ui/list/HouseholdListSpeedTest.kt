/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.portalinstaller.ui.list

import android.os.Bundle
import android.view.Choreographer
import androidx.activity.ComponentActivity
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.portalinstaller.data.companion.CompanionDevice
import com.portalinstaller.data.list.HouseholdListController
import com.portalinstaller.data.list.HouseholdListUiState
import com.portalinstaller.data.list.ListItem
import com.portalinstaller.data.list.ListPortal
import com.portalinstaller.data.list.ListView
import com.portalinstaller.data.list.PrefsHouseholdListStore
import com.portalinstaller.ui.theme.PortalTheme
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import org.json.JSONArray
import org.json.JSONObject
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

    /** "Clear done" with 600 things and its Undo, through the real controller and a Portal that answers at once. */
    @Test fun undoOfAWholeList() {
        val scope = MainScope()
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val store = PrefsHouseholdListStore(instrumentation.targetContext)
        store.saveQueue(emptyList()); store.saveNoRoom(null)
        val portal = QuickPortal((1..600).map { JSONObject().put("id", "h$it").put("text", "Thing $it").put("done", true).put("order", it.toDouble())
            .put("addedBy", "Kitchen").put("addedAt", 1_000L).put("updatedAt", 1_000L).put("doneBy", "Kitchen").put("doneAt", 1_000L) })
        val controller = HouseholdListController(scope, { listOf(portal) }, store, { "Phone" })
        compose.setContent {
            val state by controller.state.collectAsState()
            PortalTheme(darkTheme = true) { HouseholdListContent(state, controller) }
        }
        compose.runOnUiThread { controller.start() }
        compose.waitUntil(20_000) { controller.state.value.view.done.size == 600 && !controller.state.value.syncing }
        compose.runOnUiThread { controller.clearDone() }
        compose.waitUntil(20_000) { controller.state.value.view.done.isEmpty() && controller.state.value.pending == 0 }
        compose.waitForIdle()
        val gaps = mutableListOf<Long>()
        var last = 0L
        var watching = true
        var call = 0L
        compose.runOnUiThread {
            Choreographer.getInstance().postFrameCallback(object : Choreographer.FrameCallback {
                override fun doFrame(now: Long) {
                    if (last != 0L) gaps += (now - last) / 1_000_000
                    last = now
                    if (watching) Choreographer.getInstance().postFrameCallback(this)
                }
            })
        }
        Thread.sleep(300)
        val start = System.nanoTime()
        compose.runOnUiThread { val begin = System.nanoTime(); controller.undo(); call = (System.nanoTime() - begin) / 1_000_000 }
        compose.waitUntil(60_000) { controller.state.value.view.done.size == 600 && controller.state.value.pending == 0 }
        val all = (System.nanoTime() - start) / 1_000_000
        compose.runOnUiThread { watching = false }
        android.util.Log.i("HouseholdListSpeed", "undo of 600 things: the tap takes $call ms, all sent after $all ms, longest frames ${gaps.sortedDescending().take(5)} ms, " +
            "over 100 ms: ${gaps.count { it > 100 }}, over 32 ms: ${gaps.count { it > 32 }} of ${gaps.size}")
        store.saveQueue(emptyList())
        scope.cancel()
    }

    private class QuickPortal(private var items: List<JSONObject>) : ListPortal {
        override val device = CompanionDevice("k", "Kitchen", "http://portal:8723")
        private var removed = emptyMap<String, JSONObject>()
        private fun state() = JSONObject().put("ok", true).put("revision", "%012x".format(items.size + 1)).put("portal", "Kitchen")
            .put("items", JSONArray(items)).put("usedBefore", JSONArray())
        override suspend fun get() = state()
        override suspend fun post(body: JSONObject): JSONObject {
            val actions = body.getJSONArray("actions").let { a -> (0 until a.length()).map(a::getJSONObject) }
            for (a in actions) when (a.getString("op")) {
                "clear_done" -> {
                    val ids = a.getJSONArray("ids").let { i -> (0 until i.length()).map(i::getString) }.toSet()
                    removed = removed + items.filter { it.getString("id") in ids }.associateBy { it.getString("id") }
                    items = items.filterNot { it.getString("id") in ids }
                }
                "restore" -> removed[a.getString("id")]?.let { items = items + it }
            }
            return state().put("results", JSONArray(actions.map { JSONObject().put("aid", it.getString("aid")).put("status", "applied") }))
        }
    }

    private fun timed(change: () -> Unit): Long {
        val start = System.nanoTime()
        compose.runOnUiThread(change)
        compose.waitForIdle()
        return (System.nanoTime() - start) / 1_000_000
    }
}
