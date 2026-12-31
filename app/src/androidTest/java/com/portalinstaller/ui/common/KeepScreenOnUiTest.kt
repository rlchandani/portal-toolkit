/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.portalinstaller.ui.common

import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Reads the view's own flag: the test runner keeps the window awake by itself. */
@RunWith(AndroidJUnit4::class)
class KeepScreenOnUiTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun theScreenStaysOnUntilTheLastHolderLeaves() {
        var holders by mutableIntStateOf(0)
        lateinit var view: View
        compose.setContent {
            view = LocalView.current
            if (holders > 0) KeepScreenOn()
            if (holders > 1) KeepScreenOn()
        }
        listOf(0 to false, 1 to true, 2 to true, 1 to true, 0 to false).forEach { (count, on) ->
            compose.runOnIdle { holders = count }
            compose.runOnIdle { assertEquals("$count holders", on, view.keepScreenOn) }
        }
    }
}
