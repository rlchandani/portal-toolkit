/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.portalinstaller.share

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.portalinstaller.data.companion.GroupOperation
import com.portalinstaller.data.companion.GroupWorkItem
import com.portalinstaller.data.companion.GroupWorkKind
import com.portalinstaller.data.companion.GroupWorkStatus
import com.portalinstaller.ui.controlcenter.GroupProgressPanel
import com.portalinstaller.ui.theme.PortalTheme
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** One Portal has the photos and the others follow: the words, and a picture of each look in the test's output. */
@RunWith(AndroidJUnit4::class)
class SharedPhotosUiTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private data class Look(val dark: Boolean, val fontScale: Float) {
        override fun toString() = "${if (dark) "dark" else "light"}-$fontScale"
    }
    private val looks = listOf(false, true).flatMap { dark -> listOf(1.0f, 1.3f).map { Look(dark, it) } }
    private var look by mutableStateOf(looks.first())

    private val rooms = listOf(ShareRoom("a", "Kitchen"), ShareRoom("b", "Living Area"), ShareRoom("c", "Bedroom"))
    private val items = listOf(ShareItem("1", "beach.jpg", 3_000_000), ShareItem("2", "sunset.jpg", 4_000_000))
    private val job = rooms.fold(ShareJob("j", ShareKind.PHOTOS, "Phone", 0, rooms, items)) { job, room ->
        items.fold(job) { acc, item ->
            acc.with(room.id, item.id, if (room.id == "a") ItemState(ItemStatus.CONFIRMED, item.bytes)
                else ItemState(ItemStatus.FOLLOWING, reason = "Kitchen", source = "a"))
        }
    }

    @Test fun theShareSheetSaysWhoHasThePhotosAndWhoFollows() {
        var stopped = 0
        show {
            SheetScaffold({}) {
                ShareJobReport(job) { File("/no-such-file") }
                FollowingActions({}) { stopped++ }
            }
        }
        inEveryLook("share-following") {
            compose.onNodeWithText("On Kitchen. Living Area and Bedroom follow.", useUnmergedTree = true).assertIsDisplayed()
            compose.onNodeWithText("The Portals share them with each other, usually within a minute. " +
                "If that doesn’t happen, Portal Toolkit sends them.", useUnmergedTree = true).assertIsDisplayed()
            compose.onAllNodesWithText("On Kitchen", useUnmergedTree = true).assertCountEquals(2)
            compose.onAllNodesWithText("Follows from Kitchen", useUnmergedTree = true).assertCountEquals(4)
            compose.onNodeWithText("Done").assertIsDisplayed()
            compose.onNodeWithText("Stop").assertIsDisplayed()
        }
        compose.onNodeWithText("Stop").performClick()
        compose.runOnIdle { assertEquals(1, stopped) }
    }

    @Test fun thePhotosPageSaysWhoFollows() {
        val operation = GroupOperation(1, "Send 1 photo(s)", GroupWorkKind.PHOTOS, rooms.map { room ->
            GroupWorkItem(room.id, room.name, "Image 1", "/sdcard/Pictures/Immortal",
                if (room.id == "a") GroupWorkStatus.SUCCEEDED else GroupWorkStatus.FOLLOWING,
                if (room.id == "a") "Confirmed by Portal." else "Copies it from Kitchen, usually within a minute.")
        })
        show {
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
                GroupProgressPanel(listOf(operation), {}, {}, {})
            }
        }
        inEveryLook("photos-following") {
            compose.onNodeWithText("1 confirmed · 0 failed · 0 cancelled · 2 on the way from another Portal").performScrollTo().assertIsDisplayed()
            compose.onNodeWithText("Living Area · Image 1: Follows").performScrollTo().assertIsDisplayed()
            compose.onAllNodesWithText("Copies it from Kitchen, usually within a minute.").assertCountEquals(2)
            compose.onNodeWithText("Dismiss results").assertDoesNotExist()
        }
    }

    private fun show(content: @Composable () -> Unit) = compose.setContent {
        PortalTheme(darkTheme = look.dark) {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, look.fontScale)) {
                Surface(Modifier.fillMaxSize()) { content() }
            }
        }
    }

    private fun inEveryLook(name: String, check: () -> Unit) = looks.forEach {
        compose.runOnIdle { look = it }
        compose.waitForIdle()
        check()
        save("$name-$it.png")
    }

    /** Gradle fetches what lies in its own output folder; without one the app's folder has to do. */
    private fun save(name: String) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val fetched = InstrumentationRegistry.getArguments().getString("additionalTestOutputDir")?.let(::File)
        val own = instrumentation.targetContext.getExternalFilesDir("qa")
        // Asking for it makes Android create the app's media folder, which Gradle's lies in.
        @Suppress("DEPRECATION") instrumentation.targetContext.externalMediaDirs
        val directory = listOfNotNull(fetched, own).first { (it.isDirectory || it.mkdirs()) && it.canWrite() }
        val image = compose.onRoot().captureToImage().asAndroidBitmap()
        try {
            File(directory, name).outputStream().use { check(image.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        } finally { image.recycle() }
    }
}
