/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.portalinstaller.ui.calls

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import com.portalinstaller.MainActivity
import com.portalinstaller.data.calls.CallActionReceiver
import com.portalinstaller.data.calls.PhoneCallEvent
import com.portalinstaller.data.calls.PhoneCalls
import com.portalinstaller.data.calls.PhoneEndReason
import com.portalinstaller.data.calls.PortalMessage
import com.portalinstaller.data.calls.rings
import com.portalinstaller.ui.controlcenter.NoticeLaunch
import com.portalinstaller.ui.controlcenter.NoticePage
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Every ring gets the call screen, and only one, whatever is open. The rings go in where a Portal's would, so this needs no
 * paired Portal. Microphone and camera need not be allowed: where a call is answered, the question for them counts too.
 */
@RunWith(AndroidJUnit4::class)
class CallScreenTaskUiTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context = instrumentation.targetContext

    @Before fun startClosed() = closeEverything()
    @After fun leaveClosed() = closeEverything()

    /** The fault: the app was opened over the end card of a call taken with the app closed; after that no ring had a screen. */
    @Test fun aRingAfterTheAppWasOpenedOverAnEndCard() {
        endCardUnderTheApp(5_000)
        waitUntil("the end card is over") { PhoneCalls.state.value.ended == null }
        waitUntil("the covered call screen closes itself") { callScreens().isEmpty() }
        assertInFront(MainActivity::class.java)
        ring("second")
        assertOneCallScreenInFront()
    }

    @Test fun aRingWhileTheCoveredEndCardIsStillUp() {
        endCardUnderTheApp(60_000)
        assertNotNull("the end card is still up", PhoneCalls.state.value.ended)
        ring("second")
        assertOneCallScreenInFront()
    }

    /** The likely way there for a person: the notice of a timer, the doorbell or an update, tapped on the end card. */
    @Test fun aRingAfterANoticeWasTappedOnAnEndCard() {
        endCardUnderTheApp(60_000, timerNotice())
        ring("second")
        assertOneCallScreenInFront()
    }

    @Test fun aNoticeTappedDuringACallTakenWithTheAppClosedDoesNotCoverIt() {
        ring("first")
        context.startActivity(PhoneCallActivity.intent(context))
        assertOneCallScreenInFront()
        val screen = inFront()
        context.startActivity(timerNotice())
        waitUntil("the app is open behind the call") { onMain { pages().keys.any { it is MainActivity } } }
        SystemClock.sleep(SETTLE_MS)
        assertOneCallScreenInFront()
        assertSame(screen, inFront())
        decline()
        onMain { PhoneCalls.dismissEnded() }
        assertInFront(MainActivity::class.java)
    }

    @Test fun afterEachCallTheAppIsBackWhereItWas() {
        openApp()
        val app = inFront()
        repeat(2) { n ->
            ring("call $n")
            assertOneCallScreenInFront()
            decline()
            onMain { PhoneCalls.dismissEnded() }
            waitUntil("the call screen is gone") { callScreens().isEmpty() }
            assertInFront(MainActivity::class.java)
            assertSame(app, inFront())
        }
    }

    @Test fun openingTheAppDuringACallShowsTheSameCallScreen() {
        openApp()
        ring("first")
        assertOneCallScreenInFront()
        val screen = inFront()
        assertNotEquals("the call has a task of its own", taskOf(MainActivity::class.java), taskOf(PhoneCallActivity::class.java))
        listOf(appIntent(), timerNotice()).forEach { intent ->
            context.startActivity(intent)
            // The app comes up first and hands over to the call: wait until that has settled.
            SystemClock.sleep(SETTLE_MS)
            assertOneCallScreenInFront()
            assertSame(screen, inFront())
        }
    }

    /** Just after the call came up, Android has paused the app's page but not stopped it yet. Opening the app then hid the call. */
    @Test fun openingTheAppAtOnceWhenTheCallComesUpDoesNotHideIt() {
        openApp()
        val app = checkNotNull(inFront())
        val opener = OpensTheAppAtOnce()
        app.application.registerActivityLifecycleCallbacks(opener)
        try {
            ring("first")
            waitUntil("the app came up over the call") { opener.appCameUp }
            SystemClock.sleep(SETTLE_MS)
            assertOneCallScreenInFront()
            assertTrue(PhoneCalls.state.value.rings("first"))
        } finally {
            app.application.unregisterActivityLifecycleCallbacks(opener)
        }
    }

    /** Opens the app once, in the very moment the call screen is in front. */
    private inner class OpensTheAppAtOnce : Application.ActivityLifecycleCallbacks {
        private var opened = false
        @Volatile var appCameUp = false
            private set

        override fun onActivityResumed(activity: Activity) {
            if (activity is PhoneCallActivity && !opened) { opened = true; context.startActivity(appIntent()) }
            if (activity is MainActivity && opened) appCameUp = true
        }
        override fun onActivityCreated(activity: Activity, state: Bundle?) = Unit
        override fun onActivityStarted(activity: Activity) = Unit
        override fun onActivityPaused(activity: Activity) = Unit
        override fun onActivityStopped(activity: Activity) = Unit
        override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) = Unit
        override fun onActivityDestroyed(activity: Activity) = Unit
    }

    /** It would open the microphone and the camera without a tap. */
    @Test fun anAnswerForAnEarlierCallNeverTakesTheNextOne() {
        ring("first")
        decline(60_000)
        context.startActivity(PhoneCallActivity.intent(context, answerCallId = "first")) // tapped just as the call ended
        assertOneCallScreenInFront()
        ring("second")
        assertStillRings("second")
        val page = checkNotNull(inFront())
        onMain { page.recreate() }
        waitUntil("the page is made again") { inFront().let { it is PhoneCallActivity && it !== page } }
        assertStillRings("second")
        context.startActivity(PhoneCallActivity.intent(context, answerCallId = "first"))
        assertStillRings("second")
        context.sendBroadcast(CallActionReceiver.decline(context, "first"))
        assertStillRings("second")
    }

    /** The other side of the test above: the same intent with the right call does answer, or asks for the microphone first. */
    @Test fun anAnswerForTheRingingCallTakesIt() {
        ring("first")
        context.startActivity(PhoneCallActivity.intent(context, answerCallId = "first"))
        waitUntil("it is answered, or Android asks for the microphone") {
            !PhoneCalls.state.value.rings("first") || (callScreens().isNotEmpty() && inFront() == null)
        }
        SystemClock.sleep(SETTLE_MS)
        assertNotEquals("declined instead", PhoneEndReason.DECLINED, PhoneCalls.state.value.ended?.reason)
        assertTrue("it still rings and nothing is asked", !PhoneCalls.state.value.rings("first") || inFront() == null)
    }

    private fun assertStillRings(id: String) {
        SystemClock.sleep(SETTLE_MS)
        assertTrue("$id does not ring any more", PhoneCalls.state.value.rings(id))
        assertOneCallScreenInFront() // and no question for the microphone over it
    }

    // ---- what a person or a Portal does ----

    private fun endCardUnderTheApp(cardMs: Long, opens: Intent = appIntent()) {
        ring("first")
        context.startActivity(PhoneCallActivity.intent(context)) // what the ringing notice does
        assertOneCallScreenInFront()
        decline(cardMs)
        assertNotNull(PhoneCalls.state.value.ended)
        openApp(opens)
    }

    private fun appIntent() = Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    private fun timerNotice() = NoticeLaunch.intent(context, NoticePage.TIMERS)

    private fun openApp(by: Intent = appIntent()) {
        context.startActivity(by)
        assertInFront(MainActivity::class.java)
    }

    private fun ring(id: String) = onMain {
        PhoneCalls.dispatch(PhoneCallEvent.FromPortal("test-session", "test-portal", PortalMessage.Ring(id, video = false, name = "Kitchen"),
            System.currentTimeMillis()))
    }

    /** [cardMs]: how much longer than usual the end card stays, so that a slow device still opens the app over it. */
    private fun decline(cardMs: Long = 0) = onMain { PhoneCalls.dispatch(PhoneCallEvent.Decline(System.currentTimeMillis() + cardMs)) }

    private fun closeEverything() {
        onMain {
            PhoneCalls.hangUp()
            PhoneCalls.dismissEnded()
            NoticeLaunch.pending.value?.let(NoticeLaunch::consume)
            pages().keys.forEach { it.finishAndRemoveTask() }
        }
        waitUntil("everything is closed") { onMain { pages().isEmpty() } }
        assertNull(PhoneCalls.state.value.call)
    }

    // ---- what is on the screen ----

    private fun assertOneCallScreenInFront() {
        assertInFront(PhoneCallActivity::class.java)
        assertEquals("call screens", 1, callScreens().size)
    }

    private fun assertInFront(page: Class<out Activity>) = waitUntil("${page.simpleName} is in front") { page.isInstance(inFront()) }

    private fun inFront(): Activity? = onMain { pages().entries.firstOrNull { it.value == Stage.RESUMED }?.key }

    private fun callScreens(): List<Activity> = onMain { pages().keys.filterIsInstance<PhoneCallActivity>() }

    private fun taskOf(page: Class<out Activity>): Int = onMain { pages().keys.first(page::isInstance).taskId }

    /** The app's pages that are not closing (main thread). */
    private fun pages(): Map<Activity, Stage> = Stage.values().filter { it != Stage.DESTROYED }.flatMap { stage ->
        ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(stage).filterNot { it.isFinishing }.map { it to stage }
    }.toMap()

    private fun <T> onMain(block: () -> T): T {
        var result: Result<T>? = null
        instrumentation.runOnMainSync { result = runCatching(block) }
        return checkNotNull(result).getOrThrow()
    }

    private fun waitUntil(what: String, done: () -> Boolean) {
        val end = SystemClock.uptimeMillis() + WAIT_MS
        while (!done()) {
            if (SystemClock.uptimeMillis() > end) throw AssertionError("Not after ${WAIT_MS / 1000} s: $what")
            SystemClock.sleep(POLL_MS)
        }
    }

    private companion object {
        const val WAIT_MS = 15_000L
        const val POLL_MS = 50L
        const val SETTLE_MS = 2_000L
    }
}
