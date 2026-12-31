/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.portalinstaller.ui.controlcenter

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.portalinstaller.MainActivity
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** A tapped notice in the real app, from closed and from open. Needs no paired Portal. */
@RunWith(AndroidJUnit4::class)
class NoticeLaunchUiTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun fromClosedItOpensItsPageAndRotatingDoesNotOpenItAgain() {
        ActivityScenario.launch<MainActivity>(NoticeLaunch.intent(context, NoticePage.TIMERS)).use { app ->
            waitForText("‹ Timers")
            compose.onNodeWithText("‹ Timers").performClick()
            waitForText("Your Portal")
            app.recreate()
            waitForText("Your Portal")
            assertEquals(0, compose.onAllNodesWithText("‹ Timers").fetchSemanticsNodes().size)
        }
    }

    @Test fun fromOpenItReusesTheSameApp() {
        ActivityScenario.launch(MainActivity::class.java).use {
            waitForText("Your Portal")
            tap(NoticeLaunch.intent(context, NoticePage.TIMERS))
            waitForText("‹ Timers")
            assertEquals(1, activitiesInTheApp())
        }
    }

    @Test fun anotherAppCanNotAskForAPageThatIsNotOnTheList() {
        ActivityScenario.launch(MainActivity::class.java).use {
            waitForText("Your Portal")
            tap(NoticeLaunch.intent(context, NoticePage.TIMERS).putExtra(NoticeLaunch.EXTRA_PAGE, "snapshots"))
            compose.waitForIdle()
            waitForText("Your Portal")
        }
    }

    private fun tap(intent: Intent) = context.startActivity(intent)

    private fun activitiesInTheApp(): Int =
        context.getSystemService(ActivityManager::class.java).appTasks.sumOf { it.taskInfo.numActivities }

    private fun waitForText(text: String) =
        compose.waitUntil(10_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
}
