/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.portalinstaller.ui

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.portalinstaller.data.chores.ChoreDraft
import com.portalinstaller.data.chores.KidDraft
import com.portalinstaller.data.house.HouseConfirm
import com.portalinstaller.data.house.HouseRepository
import com.portalinstaller.data.reminders.ReminderBoard
import com.portalinstaller.data.reminders.ReminderDraft
import com.portalinstaller.data.routines.RoutineTemplates
import com.portalinstaller.ui.chores.ChoreEditorSheet
import com.portalinstaller.ui.chores.KidEditorSheet
import com.portalinstaller.ui.common.FormSheetBody
import com.portalinstaller.ui.house.HouseConfirmSheet
import com.portalinstaller.ui.reminders.ReminderEditorSheet
import com.portalinstaller.ui.routines.PicturePickerSheet
import com.portalinstaller.ui.routines.PreviewSheet
import com.portalinstaller.ui.routines.SkipDaysSheet
import com.portalinstaller.ui.routines.TimeSheet
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** A sheet with a form shows its main button at once: nobody has to pull it up or scroll first. */
@RunWith(AndroidJUnit4::class)
class FormSheetsUiTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val morning = RoutineTemplates.create("morning")

    @Test fun reminder() = showsAtOnce("Save") { Reminder {} }
    @Test fun kid() = showsAtOnce("Save") { KidEditorSheet(KidDraft(), false, {}, {}, {}) }
    @Test fun chore() = showsAtOnce("Save") { ChoreEditorSheet(ChoreDraft(), emptyList(), MONDAY, false, {}, {}, {}) }
    @Test fun routinePicture() = showsAtOnce("Done") { PicturePickerSheet(null, "shirt", {}, {}, { _, _ -> }) }
    @Test fun routineTime() = showsAtOnce("OK") { TimeSheet("Starts at", 435, false, {}, {}) }
    @Test fun routineSkipDays() = showsAtOnce("Done") { SkipDaysSheet(morning, MONDAY, "Den", {}, {}) }
    @Test fun routinePreview() = showsAtOnce("Try it on Den") { PreviewSheet(morning, "Den", false, false, {}, {}) }

    @Test fun theLastSettingOfTheChoreCanBeScrolledIntoViewAboveSave() {
        compose.setContent { ChoreEditorSheet(ChoreDraft(), emptyList(), MONDAY, false, {}, {}, {}) }
        compose.onNodeWithText("Stars wait until you say OK here.").performScrollTo().assertIsDisplayed()
        assertWhole("Save")
    }

    @Test fun typingKeepsSaveInView() {
        compose.setContent { Reminder {} }
        compose.onNode(hasSetTextAction()).performClick()
        compose.onNode(hasSetTextAction()).performTextInput("Water the plants")
        compose.waitForIdle()
        assertWhole("Save")
    }

    @Test fun pullingTheSheetDownClosesIt() {
        var open by mutableStateOf(true)
        compose.setContent { if (open) Reminder { open = false } }
        compose.waitForIdle()
        val down = compose.activity.resources.displayMetrics.heightPixels.toFloat()
        compose.onNodeWithContentDescription("Drag handle", useUnmergedTree = true)
            .performTouchInput { swipe(center, center + Offset(0f, down), durationMillis = 400) }
        compose.waitUntil(5_000) { !open }
    }

    /** Below a small phone's status bar and the sheet's handle, upright and on its side, with large text. */
    @Test fun aLongFormOnASmallPhoneKeepsItsButtonInView() {
        listOf(DpSize(320.dp, 560.dp), DpSize(320.dp, 300.dp), DpSize(560.dp, 270.dp)).let { sizes ->
            var size by mutableStateOf(sizes.first())
            compose.setContent { SmallPhone(size) { LongForm() } }
            sizes.forEach {
                compose.runOnIdle { size = it }
                compose.waitForIdle()
                assertWhole("Save")
                compose.onNodeWithText("The end").performScrollTo().assertIsDisplayed()
                assertWhole("Save")
            }
        }
    }

    /** On its side with the keyboard open there is room for the field only: it keeps the focus, and Save is one scroll away. */
    @Test fun theKeyboardOnASmallPhoneOnItsSideLeavesTheFieldInView() {
        var height by mutableStateOf(270.dp)
        compose.setContent { SmallPhone(DpSize(320.dp, height)) { LongForm() } }
        compose.onNode(hasSetTextAction()).performClick().assertIsFocused()
        compose.runOnIdle { height = 110.dp }
        compose.waitForIdle()
        compose.onNode(hasSetTextAction()).assertIsFocused().assertIsDisplayed()
        compose.onNodeWithText("Save").performScrollTo()
        assertWhole("Save")
    }

    /** Split screen, a small free window, or a phone on its side with the keyboard open. */
    @Test fun aSheetWithItsOwnListWorksWithAlmostNoRoom() {
        var height by mutableStateOf(400.dp)
        compose.setContent {
            SmallPhone(DpSize(320.dp, height)) {
                FormSheetBody(buttons = { Button(onClick = {}) { Text("Save") } }, scrolls = false) {
                    OutlinedTextField("", {}, Modifier.fillMaxWidth())
                    LazyColumn(Modifier.weight(1f, fill = false).testTag(LIST)) { items(50) { Text("Row $it") } }
                }
            }
        }
        assertWhole("Save")
        compose.onNode(hasSetTextAction()).performClick().assertIsFocused()
        listOf(180.dp, 110.dp).forEach {
            compose.runOnIdle { height = it }
            compose.waitForIdle()
            compose.onNode(hasSetTextAction()).assertIsFocused()
            compose.onNodeWithTag(LIST).performScrollToIndex(49)
            compose.onNodeWithText("Row 49").performScrollTo().assertIsDisplayed()
            compose.onNodeWithText("Save").performScrollTo()
            assertWhole("Save")
        }
    }

    @Test fun aSheetWithItsOwnGridWorksWithAlmostNoRoom() {
        compose.setContent {
            SmallPhone(DpSize(320.dp, 180.dp)) {
                FormSheetBody(buttons = { Button(onClick = {}) { Text("Done") } }, scrolls = false) {
                    LazyVerticalGrid(GridCells.Fixed(5), Modifier.weight(1f, fill = false)) { items(40) { Text("$it") } }
                }
            }
        }
        compose.onNodeWithText("Done").performScrollTo()
        assertWhole("Done")
    }

    /** The PIN pad's sheet scrolls; a tap on a key must still be a tap. */
    @Test fun everyTapOnThePinPadCounts() {
        var code: String? = null
        val confirm = HouseConfirm("pin", "ticket", "Disarm", "", "Disarm now", code = true, camera = null)
        val repository = HouseRepository.create(compose.activity)
        compose.setContent { HouseConfirmSheet(confirm, repository, onConfirmed = { code = it }, onCancel = {}) }
        listOf("1", "2", "5", "8").forEach { compose.onNodeWithContentDescription(it).performScrollTo().performClick() }
        compose.onNodeWithContentDescription("Disarm now").performScrollTo().performClick()
        compose.runOnIdle { assertEquals("1258", code) }
    }

    @Composable private fun Reminder(onDismiss: () -> Unit) =
        ReminderEditorSheet(ReminderDraft(), ReminderBoard(), 1_795_000_000_000L, ZoneId.of("UTC"), false, false, onDismiss) {}

    @Composable private fun LongForm() = FormSheetBody(buttons = { Button(onClick = {}) { Text("Save") } }) {
        OutlinedTextField("", {}, Modifier.fillMaxWidth())
        Box(Modifier.fillMaxWidth().height(900.dp))
        Text("The end")
    }

    @Composable private fun SmallPhone(size: DpSize, content: @Composable () -> Unit) =
        CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale = 1.3f)) {
            Box(Modifier.size(size).testTag(PHONE)) { content() }
        }

    private fun showsAtOnce(button: String, sheet: @Composable () -> Unit) {
        compose.setContent { sheet() }
        compose.waitForIdle()
        assertWhole(button)
    }

    /** The button is inside its window with its whole height, and inside the small phone where a test has one. */
    private fun assertWhole(button: String) {
        val node = compose.onNodeWithText(button).assertIsDisplayed().fetchSemanticsNode()
        assertEquals("$button is cut off", node.size.height.toFloat(), node.boundsInWindow.height, 1f)
        val phone = compose.onAllNodes(hasTestTag(PHONE)).fetchSemanticsNodes().firstOrNull() ?: return
        assertTrue("$button lies below the edge", node.boundsInWindow.bottom <= phone.boundsInWindow.bottom + 1f)
    }

    private companion object {
        /** Monday 9 November 2026. */
        const val MONDAY = 20766
        const val PHONE = "small-phone"
        const val LIST = "list"
    }
}
