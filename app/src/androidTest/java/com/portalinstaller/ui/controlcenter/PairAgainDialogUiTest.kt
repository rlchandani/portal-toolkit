/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.portalinstaller.ui.controlcenter

import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.portalinstaller.data.companion.CompanionDevice
import com.portalinstaller.data.companion.ControlCenterState
import com.portalinstaller.data.companion.DiscoveredPortal
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Whoever has a Portal's old address must not get the next PIN because the app fills that address in. */
@RunWith(AndroidJUnit4::class)
class PairAgainDialogUiTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val old = "http://192.168.1.20:8723"
    private val found = "http://192.168.1.30:8723"
    private var address by mutableStateOf("")
    private var proven by mutableStateOf(ProvenAddress(looking = true))
    private val paired = mutableListOf<String>()

    private fun show(again: String?) = compose.setContent {
        PairPortalDialog(ControlCenterState(devices = listOf(CompanionDevice("k", "Kitchen", old)),
            discovered = listOf(DiscoveredPortal("Kitchen · 192.168.1.20:8723", "http://192.168.1.66:8723"), DiscoveredPortal("Kitchen", found))), address, again, proven, onAddress = { address = it }, onDismiss = {},
            onPair = { to, _ -> paired += to })
    }

    @Test fun withoutAProofTheAddressIsEmptyAndNamesShowWhereTheyAre() {
        show("Kitchen")
        compose.onNodeWithText("Pair Kitchen again").assertIsDisplayed()
        compose.onNodeWithText("Looking for Kitchen…").performScrollTo().assertIsDisplayed()
        compose.runOnIdle { proven = ProvenAddress(looking = false) }
        compose.onNodeWithText("Enter the address that Kitchen shows", substring = true).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("192.168.1.20", substring = true).assertDoesNotExist()
        compose.onNodeWithText("Six-digit PIN").performScrollTo().performTextInput("123456")
        compose.onNodeWithText("Pair").assertIsNotEnabled()
        compose.onNodeWithText("calls itself “Kitchen”", useUnmergedTree = true).assertExists()
        compose.onNodeWithText("192.168.1.30:8723", useUnmergedTree = true).performScrollTo().performClick()
        compose.onNodeWithText("Pair").assertIsEnabled().performClick()
        compose.runOnIdle { assertEquals(listOf(found), paired) }
    }

    @Test fun aProvenAddressIsNamedAsSuchUntilItIsChanged() {
        address = found
        proven = ProvenAddress(looking = false, found)
        show("Kitchen")
        compose.onNodeWithText("Kitchen proved that it is at this address.").performScrollTo().assertIsDisplayed()
        compose.runOnIdle { address = "http://192.168.1.66:8723" }
        compose.onNodeWithText("Kitchen proved that it is at this address.").assertDoesNotExist()
    }

    @Test fun aNewPortalIsPairedAsBefore() {
        show(null)
        compose.onNodeWithText("Pair a Portal").assertIsDisplayed()
        compose.onNodeWithText("Looking for Kitchen…").assertDoesNotExist()
    }
}
