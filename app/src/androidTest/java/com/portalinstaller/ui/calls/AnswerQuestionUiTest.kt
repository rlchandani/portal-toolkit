/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.portalinstaller.ui.calls

import android.Manifest
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.PackageManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.core.app.ActivityOptionsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.portalinstaller.data.calls.PhoneCallEvent
import com.portalinstaller.data.calls.PhoneCalls
import com.portalinstaller.data.calls.PhoneEndReason
import com.portalinstaller.data.calls.PortalMessage
import com.portalinstaller.data.calls.rings
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Answer while the microphone isn't allowed yet. The question itself is played by the test, so the phone's own settings don't matter. */
@RunWith(AndroidJUnit4::class)
class AnswerQuestionUiTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val questions = Questions()
    private lateinit var answer: (String, Boolean) -> Unit

    @Before fun aCallRings() {
        val owner = object : ActivityResultRegistryOwner { override val activityResultRegistry: ActivityResultRegistry = questions }
        compose.setContent {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides owner, LocalContext provides NothingAllowed(LocalContext.current)) {
                answer = rememberAnswer()
            }
        }
        compose.waitForIdle()
        // From here on the real call screen covers this page, so the test no longer waits for Compose.
        onMain {
            PhoneCalls.dispatch(PhoneCallEvent.FromPortal("test-session", "test-portal", PortalMessage.Ring(CALL, video = false, name = "Kitchen"),
                System.currentTimeMillis()))
        }
        assertTrue(PhoneCalls.state.value.rings(CALL))
    }

    @After fun itIsOver() = onMain { PhoneCalls.hangUp(); PhoneCalls.dismissEnded() }

    @Test fun aDoubleTapAsksOnceAndTheReplyStillCounts() {
        onMain { answer(CALL, false); answer(CALL, false) }
        assertEquals("questions", 1, questions.asked.size)
        assertTrue("a double tap must not decline", PhoneCalls.state.value.rings(CALL))
        onMain { questions.reply(mapOf(Manifest.permission.RECORD_AUDIO to false, Manifest.permission.CAMERA to false)) }
        assertFalse(PhoneCalls.state.value.rings(CALL))
        assertEquals(PhoneEndReason.DECLINED, PhoneCalls.state.value.ended?.reason)
    }

    @Test fun aQuestionWithoutAReplyLeavesTheCallRinging() {
        onMain { answer(CALL, false); questions.reply(emptyMap()) }
        assertTrue(PhoneCalls.state.value.rings(CALL))
        onMain { answer(CALL, false) }
        assertEquals("the next tap asks again", 2, questions.asked.size)
    }

    private fun onMain(block: () -> Unit) = InstrumentationRegistry.getInstrumentation().runOnMainSync(block)

    private class NothingAllowed(base: Context) : ContextWrapper(base) {
        override fun checkSelfPermission(permission: String): Int = PackageManager.PERMISSION_DENIED
    }

    private class Questions : ActivityResultRegistry() {
        val asked = mutableListOf<Int>()

        override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?) {
            asked += requestCode
        }

        fun reply(granted: Map<String, Boolean>) { dispatchResult(asked.last(), granted) }
    }

    private companion object { const val CALL = "question" }
}
