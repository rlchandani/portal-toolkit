/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.portalinstaller.ui.common

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.portalinstaller.ui.theme.PortalTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The words of the bottom bar on a phone 360 dp wide: six of them, 53 dp each. */
@RunWith(AndroidJUnit4::class)
class OneLineLabelUiTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private var fontScale by mutableFloatStateOf(1f)

    @Test fun aWordStaysWholeHoweverLargeTheLettersAre() {
        compose.setContent {
            PortalTheme(darkTheme = false) {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale)) {
                    ProvideTextStyle(MaterialTheme.typography.labelMedium) { Box(Modifier.width(53.dp)) { OneLineLabel("Settings") } }
                }
            }
        }
        for (scale in listOf(1f, 1.15f, 1.3f, 1.5f)) {
            compose.runOnIdle { fontScale = scale }
            compose.waitForIdle()
            val found = mutableListOf<TextLayoutResult>()
            compose.onNodeWithText("Settings").fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action!!(found)
            assertEquals(1, found.single().lineCount)
            assertFalse("cut off at $scale", found.single().didOverflowWidth)
        }
    }
}
