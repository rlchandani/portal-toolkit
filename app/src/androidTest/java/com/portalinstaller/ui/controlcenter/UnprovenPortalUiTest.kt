/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.portalinstaller.ui.controlcenter

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.portalinstaller.data.companion.AddressAnswer
import com.portalinstaller.data.companion.PortalGate
import com.portalinstaller.data.companion.PortalUnprovenException
import com.portalinstaller.ui.theme.PortalTheme
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The question for a Portal that proved itself before and doesn't now. */
@RunWith(AndroidJUnit4::class)
class UnprovenPortalUiTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val link = PortalGate.Link("home") {}
    private var time = 0L
    private var paired: String? = null
    private val gate = PortalGate(object : PortalGate.Phone {
        override fun link() = link
        override val inUse = true
    }, object : PortalGate.Memory {
        override fun contains(key: String) = true
        override fun add(key: String) = Unit
        override fun pairedAt(key: String): String? = null
        override fun setPairedAt(key: String, place: String) = Unit
    }, { time }) { _, _, _, _ -> AddressAnswer.REFUSED }

    private fun asks() = gate.check(link, "192.168.1.20", 8723, "token")

    @Before fun theKitchenCannotProveItself() {
        assertThrows(PortalUnprovenException::class.java) { asks() }
        time = 15_000
        assertThrows(PortalUnprovenException::class.java) { asks() }
        compose.setContent { PortalTheme(darkTheme = false) { Surface(Modifier.fillMaxSize()) { UnprovenPortalQuestion(gate, { paired = it }) { "kitchen-id" to "Kitchen" } } } }
        compose.onNodeWithText(UnprovenPortal.title("Kitchen")).assertIsDisplayed()
    }

    @Test fun pairAgainOpensItForThisPortalAndSendsNothing() {
        save("unproven-portal")
        compose.onNodeWithText(UnprovenPortal.AGAIN).performClick()
        compose.onNodeWithText(UnprovenPortal.title("Kitchen")).assertDoesNotExist()
        assertEquals("kitchen-id", paired)
        assertThrows(PortalUnprovenException::class.java) { asks() }
    }

    @Test fun notNowKeepsItAway() {
        compose.onNodeWithText(UnprovenPortal.LATER).performClick()
        compose.onNodeWithText(UnprovenPortal.title("Kitchen")).assertDoesNotExist()
        time = 60_000
        assertThrows(PortalUnprovenException::class.java) { asks() }
        assertTrue(gate.questions.value.isEmpty())
    }

    private fun save(name: String) {
        compose.waitForIdle()
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val image = instrumentation.uiAutomation.takeScreenshot()
        try { File(checkNotNull(instrumentation.targetContext.getExternalFilesDir("qa")), "$name.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) } }
        finally { image.recycle() }
    }
}
