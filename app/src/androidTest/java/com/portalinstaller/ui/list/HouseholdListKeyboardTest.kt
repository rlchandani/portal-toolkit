/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.portalinstaller.ui.list

import android.graphics.Bitmap
import android.os.Build
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.portalinstaller.MainActivity
import com.portalinstaller.data.list.NoRoom
import com.portalinstaller.data.list.PrefsHouseholdListStore
import java.io.File
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Pictures of the whole app on a small screen: somebody types while things that found no room are shown above the field. Look at them: Android
 * does not tell the app here what its keyboard covers, so a hidden field would still count as displayed. Emulators only.
 */
@RunWith(AndroidJUnit4::class)
class HouseholdListKeyboardTest {
    @get:Rule val compose = createEmptyComposeRule()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val store = PrefsHouseholdListStore(instrumentation.targetContext)

    @Before fun onlyOnAnEmulator() = assumeTrue(Build.HARDWARE in listOf("ranchu", "goldfish"))

    @Test fun picturesWithTheKeyboardClosedAndOpen() {
        try {
            store.saveNoRoom(NoRoom(listOf("Lemons", "Yogurt", "Rice", "Oat milk", "Tea", "Bananas"), true, 600))
            ActivityScenario.launch(MainActivity::class.java).use {
                compose.waitUntil(20_000) { compose.onAllNodesWithText("List").fetchSemanticsNodes().isNotEmpty() }
                compose.onNode(hasText("List") and hasClickAction()).performClick()
                compose.waitUntil(10_000) { compose.onAllNodesWithText("Add again").fetchSemanticsNodes().isNotEmpty() }
                save("keyboard-before")
                compose.onNode(hasSetTextAction()).performClick()
                Thread.sleep(2_500) // the keyboard slides in
                save("keyboard-open")
                compose.onNode(hasSetTextAction()).assertIsDisplayed()
                compose.onNodeWithText("Add again").assertIsDisplayed()
            }
        } finally {
            store.saveNoRoom(null)
        }
    }

    /** With the keyboard, which is no part of the app. */
    private fun save(name: String) {
        val scale = instrumentation.targetContext.resources.configuration.fontScale
        val directory = checkNotNull(instrumentation.targetContext.getExternalFilesDir("qa"))
        val image = instrumentation.uiAutomation.takeScreenshot()
        try {
            File(directory, "$name-$scale.png").outputStream().use { check(image.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        } finally { image.recycle() }
    }
}
