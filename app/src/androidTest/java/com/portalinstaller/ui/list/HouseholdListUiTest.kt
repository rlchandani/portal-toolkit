/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.portalinstaller.ui.list

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Density
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.portalinstaller.data.list.HouseholdListController
import com.portalinstaller.data.list.HouseholdListStatus
import com.portalinstaller.data.list.HouseholdListUiState
import com.portalinstaller.data.list.ListItem
import com.portalinstaller.data.list.ListView
import com.portalinstaller.data.list.NoRoom
import com.portalinstaller.data.list.PrefsHouseholdListStore
import com.portalinstaller.data.list.RowMeta
import com.portalinstaller.data.list.RowMetaKind
import com.portalinstaller.data.list.StatusKind
import com.portalinstaller.data.list.StatusLine
import com.portalinstaller.ui.theme.PortalTheme
import java.io.File
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** A full household list stays quick to scroll and keeps its place, and what found no room stays in sight. */
@RunWith(AndroidJUnit4::class)
class HouseholdListUiTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val scope = MainScope()
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val controller = HouseholdListController(scope, { emptyList() }, PrefsHouseholdListStore(context), { "Phone" })
    private var state by mutableStateOf(HouseholdListUiState())
    private var dark by mutableStateOf(false)
    private var fontScale by mutableStateOf(1f)

    @After fun tearDown() = scope.cancel()

    private fun items(n: Int, done: Boolean = false) = (1..n).map {
        ListItem("${if (done) "d" else "h"}$it", "Thing $it", done, it.toDouble(), "Kitchen", 1_000L, 1_000L)
    }

    private fun list(open: List<ListItem>, done: List<ListItem> = emptyList(), noRoom: NoRoom? = null) =
        HouseholdListUiState(loaded = true, view = ListView(open, done, emptySet()),
            status = StatusLine(StatusKind.OK, "Up to date with both Portals"), noRoom = noRoom)

    private fun show() = compose.setContent {
        PortalTheme(darkTheme = dark) {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale)) {
                Surface(Modifier.fillMaxSize()) { HouseholdListContent(state, controller) }
            }
        }
    }

    /** The rows that exist right now, from top to bottom as TalkBack meets them. */
    private fun rows(): List<String> = compose.onAllNodesWithContentDescription("Tick Thing", substring = true).fetchSemanticsNodes()
        .map { it.config.getOrNull(SemanticsProperties.ContentDescription)!!.single().removePrefix("Tick ") }

    @Test fun onlyTheRowsInSightAreBuilt() {
        for (n in listOf(HouseholdListStatus.LIST_MAX, 900)) {
            state = list(items(n))
            if (n == HouseholdListStatus.LIST_MAX) show()
            compose.waitForIdle()
            assertTrue("$n things, ${rows().size} rows", rows().size in 3..40)
        }
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(900)
        compose.onNodeWithText("Thing 900").assertIsDisplayed()
    }

    @Test fun rowsAreMetInTheirOrder() {
        state = list(items(600)); show()
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(300)
        val numbers = rows().map { it.removePrefix("Thing ").toInt() }
        assertEquals(numbers.sorted(), numbers)
        assertTrue(numbers.size > 2)
    }

    @Test fun theListKeepsItsPlaceWhenTheTopRowIsTicked() {
        val all = items(600)
        state = list(all, items(5, done = true)); show()
        // the status line is the first part, so this puts Thing 300 at the top
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(300)
        val top = compose.onNodeWithContentDescription("Tick Thing 300")
        top.assertIsDisplayed()
        compose.runOnIdle { state = list(all.filter { it.id != "h300" }, items(5, done = true) + all[299].copy(done = true)) }
        compose.onNodeWithContentDescription("Tick Thing 301").assertIsDisplayed()
        // something new at the top of the list doesn't push it away either
        compose.runOnIdle { state = list(listOf(all[0].copy(id = "new", text = "New thing")) + all.filter { it.id != "h300" }) }
        compose.onNodeWithContentDescription("Tick Thing 301").assertIsDisplayed()
    }

    @Test fun aRowDraggedByHandLandsWhereItIsLeftAndThePageStays() = assertEquals(200, topAfterDragging(keep = true))

    /** Why the page is told to stay: by itself the list goes after the row at its top. */
    @Test fun withoutThatThePageWouldJump() = assertEquals(202, topAfterDragging(keep = false))

    private fun topAfterDragging(keep: Boolean): Int {
        var items by mutableStateOf(items(600))
        val moves = mutableListOf<Pair<String, String?>>()
        val actions = RowActions({}, {}, {}, { id, before ->
            moves += id to before
            val row = items.first { it.id == id }; val rest = items.filter { it.id != id }
            val at = rest.indexOfFirst { it.id == before }.takeIf { it >= 0 } ?: rest.size
            items = rest.take(at) + row + rest.drop(at)
        })
        val place = LazyListState(200)
        compose.setContent {
            PortalTheme(darkTheme = false) {
                val drag = remember { RowDrag() }
                LazyColumn(Modifier.fillMaxSize(), place) {
                    openRows(items, { RowMeta(RowMetaKind.WHO, "Kitchen") }, actions, drag) {
                        if (keep) place.requestScrollToItem(place.firstVisibleItemIndex, place.firstVisibleItemScrollOffset)
                    }
                }
            }
        }
        // the row at the very top of the page, two rows down: Thing 201 behind Thing 203
        compose.onNodeWithText("Thing 201").performTouchInput {
            down(center); advanceEventTime(viewConfiguration.longPressTimeoutMillis + 100)
            repeat(10) { moveBy(Offset(0f, 2f * rowHeight() / 10)) }
            up()
        }
        compose.waitForIdle()
        assertEquals(listOf("h201" to "h204"), moves)
        if (keep) assertEquals(listOf("Thing 202", "Thing 203", "Thing 201", "Thing 204"), rows().take(4))
        return place.firstVisibleItemIndex
    }

    private fun rowHeight(): Float {
        fun top(n: Int) = compose.onNodeWithContentDescription("Tick Thing $n").fetchSemanticsNode().boundsInRoot.top
        return top(203) - top(202)
    }

    @Test fun theFieldKeepsFocusAndWordsWhileTheListChanges() {
        state = list(items(600)); show()
        val field = compose.onNode(hasSetTextAction())
        field.performClick(); field.performTextInput("Oat milk")
        compose.runOnIdle { state = list(items(599), noRoom = NoRoom(listOf("Tea"), true, 600)) }
        field.assertIsFocused()
        compose.onNodeWithText("Oat milk").assertIsDisplayed()
    }

    @Test fun whatFoundNoRoomIsSeenAnywhereInTheList() {
        val full = HouseholdListStatus.LIST_MAX
        val cards = mapOf(
            "clear-done" to (list(items(full - 4), items(4, done = true), NoRoom(listOf("Milk"), true, full)) to
                "The list is full: no room for Milk. “Clear done” usually makes room."),
            "remove" to (list(items(full), noRoom = NoRoom(listOf("Milk", "Tea"), true, full)) to
                "The list is full: no room for Milk and Tea. Remove something to make room."),
            "room-again" to (list(items(full - 1), noRoom = NoRoom(listOf("Lemons", "Yogurt", "Rice", "Tea"), true, full)) to
                "There was no room for Lemons, Yogurt, Rice and Tea. There may be some now."),
            "removed-ones" to (list(items(20), noRoom = NoRoom(listOf("Milk"), true, 20)) to
                "The list is full: no room for Milk. What was removed still takes up room for up to 30 days."),
            "older-portal" to (list(items(20), noRoom = NoRoom(listOf("Milk"), false, 20)) to "Couldn’t add Milk. The list may be full."),
            "many" to (list(items(full), noRoom = NoRoom((1..40).map { "Something rather long $it" }, true, full)) to null))
        show()
        for ((name, card) in cards) for (night in listOf(false, true)) for (scale in listOf(1f, 1.3f)) {
            compose.runOnIdle { state = card.first; dark = night; fontScale = scale }
            compose.waitForIdle()
            card.second?.let { compose.onNodeWithText(it).assertIsDisplayed() }
            compose.onNode(hasScrollToIndexAction()).performScrollToIndex(15)
            compose.onNodeWithText("Dismiss").assertIsDisplayed()
            compose.onNodeWithText("Add again").assertIsDisplayed()
            compose.onNode(hasSetTextAction()).assertIsDisplayed()
            save("no-room-$name-${if (night) "dark" else "light"}-$scale.png")
        }
    }

    /** Gradle fetches what lies in its own output folder; without one the app's folder has to do. */
    private fun save(name: String) {
        val fetched = InstrumentationRegistry.getArguments().getString("additionalTestOutputDir")?.let(::File)
        @Suppress("DEPRECATION") context.externalMediaDirs // makes Android create the folder that Gradle's lies in
        val directory = listOfNotNull(fetched, context.getExternalFilesDir("qa")).first { (it.isDirectory || it.mkdirs()) && it.canWrite() }
        val image = compose.onRoot().captureToImage().asAndroidBitmap()
        try {
            File(directory, name).outputStream().use { check(image.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        } finally { image.recycle() }
    }
}
