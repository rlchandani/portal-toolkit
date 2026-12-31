/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.portalinstaller.ui.calls

import android.content.Context
import android.graphics.Color
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.portalinstaller.data.calls.CallDirection
import com.portalinstaller.data.calls.LegPhase
import com.portalinstaller.data.calls.PhoneCall
import com.portalinstaller.data.calls.PhoneCallEvent
import com.portalinstaller.data.calls.PhoneCallMachine
import com.portalinstaller.data.calls.PhoneCallMedia
import com.portalinstaller.data.calls.PhoneCallState
import com.portalinstaller.data.calls.PhoneLeg
import com.portalinstaller.data.calls.PhonePhase
import com.portalinstaller.data.calls.PortalRef
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs
import org.junit.After
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.webrtc.EglRenderer
import org.webrtc.JavaI420Buffer
import org.webrtc.SurfaceViewRenderer
import org.webrtc.VideoFrame
import org.webrtc.VideoSink

/**
 * The real call screen and WebRTC's real renderer: a frame that comes from a Portal is drawn in the view that shows this Portal.
 * The frames are made here, white or black, so this needs no Portal, camera or microphone.
 */
@RunWith(AndroidJUnit4::class)
class CallPictureUiTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context = instrumentation.targetContext
    private lateinit var media: PhoneCallMedia
    private lateinit var screen: ActivityScenario<ComponentActivity>
    private lateinit var page: ComponentActivity
    private var call by mutableStateOf(live(KITCHEN))

    @Before fun aCallIsOn() {
        media = PhoneCallMedia(context, object : PhoneCallMedia.Events {
            override fun onConnected(peer: String) = Unit
            override fun onDisconnected(peer: String) = Unit
        })
        screen = ActivityScenario.launch(ComponentActivity::class.java)
        showCall()
    }

    @After fun itIsOver() {
        screen.close()
        onMain { media.release() }
    }

    @Test fun thePictureStaysWhileTimePassesAndAfterThePageIsMadeAgain() {
        assertDrawn(WHITE, media.remote(KITCHEN.sessionId))
        repeat(100) { n ->
            onMain { call = checkNotNull(PhoneCallMachine.reduce(PhoneCallState(call = call), PhoneCallEvent.Tick(START + n * 500L)).state.call) }
        }
        assertDrawn(BLACK, media.remote(KITCHEN.sessionId))
        screen.recreate() // the phone was turned
        showCall()
        assertDrawn(WHITE, media.remote(KITCHEN.sessionId))
    }

    @Test fun thePictureIsBackAfterThePageWasCovered() {
        assertDrawn(WHITE, media.remote(KITCHEN.sessionId))
        screen.moveToState(Lifecycle.State.CREATED)
        screen.moveToState(Lifecycle.State.RESUMED)
        assertDrawn(BLACK, media.remote(KITCHEN.sessionId))
    }

    @Test fun anotherPortalGetsANewViewWithoutThePictureOfTheOneBefore() {
        assertDrawn(WHITE, media.remote(KITCHEN.sessionId))
        val before = onMain { large() }
        onMain { call = live(OFFICE) }
        waitUntil("the office has its view") { shows(OFFICE) }
        assertNotSame(before, onMain { large() })
        waitUntil("the old view is let go") { media.remote(KITCHEN.sessionId).target == null }
        assertNull("a late frame of the kitchen under the office's name", drawn(WHITE, media.remote(KITCHEN.sessionId), QUIET_MS))
        assertDrawn(BLACK, media.remote(OFFICE.sessionId))
    }

    @Test fun whenTheFirstPortalLeavesAGroupTheOtherOneHasTheLargePicture() {
        onMain { call = live(KITCHEN).copy(legs = listOf(PhoneLeg(OFFICE, LegPhase.LIVE, START))) }
        waitUntil("both have a view") { onMain { renderers().size } == 2 && media.remote(OFFICE.sessionId).target != null }
        assertNotSame(media.remote(KITCHEN.sessionId).target, media.remote(OFFICE.sessionId).target)
        onMain { call = live(OFFICE) }
        waitUntil("one view is left") { onMain { renderers().size } == 1 }
        assertDrawn(WHITE, media.remote(OFFICE.sessionId))
        assertNull(media.remote(KITCHEN.sessionId).target)
    }

    @Test fun theOwnPictureIsBackAfterTheCameraWasOff() {
        repeat(2) {
            onMain { call = call.copy(cameraOn = true) }
            waitUntil("the own picture has its view") { onMain { renderers().size } == 2 }
            assertDrawn(WHITE, media.local) { small() }
            assertDrawn(BLACK, media.remote(KITCHEN.sessionId))
            onMain { call = call.copy(cameraOn = false) }
            waitUntil("the own picture is gone") { onMain { renderers().size } == 1 }
            assertNull(media.local.target)
        }
    }

    // ---- the screen ----

    private fun showCall() {
        screen.onActivity { page = it; it.setContent { InCallScreen(call, media) } }
        waitUntil("the picture has its view") { shows(call.portal) }
    }

    private fun shows(portal: PortalRef) = onMain { renderers().any { it === media.remote(portal.sessionId).target } }

    /** The call screen's renderers that have their place (main thread). */
    private fun renderers(): List<SurfaceViewRenderer> {
        val found = mutableListOf<SurfaceViewRenderer>()
        fun look(view: View) {
            if (view is SurfaceViewRenderer && view.width > 0) found += view
            if (view is ViewGroup) (0 until view.childCount).forEach { look(view.getChildAt(it)) }
        }
        look(page.window.decorView)
        return found
    }

    private fun large(): SurfaceViewRenderer? = renderers().maxByOrNull { it.width }
    private fun small(): SurfaceViewRenderer? = renderers().minByOrNull { it.width }

    // ---- frames ----

    private fun assertDrawn(luma: Int, from: VideoSink, where: () -> SurfaceViewRenderer? = ::large) {
        val wanted = if (luma == WHITE) 255 else 0
        var red: Int? = null
        // A frame from before may still be waiting in the renderer, so the first one drawn need not be ours.
        waitUntil("a frame of colour $wanted is drawn") {
            red = drawn(luma, from, DRAW_MS, where) ?: red
            red?.let { abs(it - wanted) <= COLOUR_TOLERANCE } == true
        }
    }

    /** Sends frames to [from] until the view has drawn one; how red its middle is then, or null when none was drawn in time. */
    private fun drawn(luma: Int, from: VideoSink, forMs: Long, where: () -> SurfaceViewRenderer? = ::large): Int? {
        val red = AtomicReference<Int?>(null)
        val listener = EglRenderer.FrameListener { picture -> red.set(Color.red(picture.getPixel(picture.width / 2, picture.height / 2))) }
        val view = checkNotNull(onMain(where)) { "no view" }
        view.addFrameListener(listener, 1f)
        val end = SystemClock.uptimeMillis() + forMs
        while (red.get() == null && SystemClock.uptimeMillis() < end) {
            val frame = frame(luma)
            from.onFrame(frame)
            frame.release()
            SystemClock.sleep(FRAME_MS)
        }
        view.removeFrameListener(listener)
        return red.get()
    }

    private fun frame(luma: Int): VideoFrame {
        fun plane(size: Int, value: Int) = ByteBuffer.allocateDirect(size).also { b -> repeat(size) { b.put(it, value.toByte()) } }
        val half = SIDE / 2
        val buffer = JavaI420Buffer.wrap(SIDE, SIDE, plane(SIDE * SIDE, luma), SIDE, plane(half * half, GREY), half, plane(half * half, GREY), half, null)
        return VideoFrame(buffer, 0, System.nanoTime())
    }

    private fun <T> onMain(block: () -> T): T {
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) return block()
        var result: Result<T>? = null
        instrumentation.runOnMainSync { result = runCatching(block) }
        return checkNotNull(result).getOrThrow()
    }

    private fun waitUntil(what: String, done: () -> Boolean) {
        val end = SystemClock.uptimeMillis() + WAIT_MS
        while (!done()) {
            if (SystemClock.uptimeMillis() > end) throw AssertionError("Not after ${WAIT_MS / 1000} s: $what")
            SystemClock.sleep(FRAME_MS)
        }
    }

    private companion object {
        const val START = 1_000L
        const val WAIT_MS = 15_000L
        const val QUIET_MS = 1_000L
        const val DRAW_MS = 3_000L
        const val FRAME_MS = 50L
        const val SIDE = 64
        /** Video luma runs from 16 to 235; 128 is no colour. */
        const val WHITE = 235
        const val BLACK = 16
        const val GREY = 128
        const val COLOUR_TOLERANCE = 40
        val KITCHEN = PortalRef("s-kitchen", "p-kitchen", "Kitchen")
        val OFFICE = PortalRef("s-office", "p-office", "Office")

        fun live(portal: PortalRef) = PhoneCall("c1", portal, CallDirection.INCOMING, video = true, phase = PhonePhase.LIVE, phaseSinceMs = START,
            cameraOn = false, connectedMs = START)
    }
}
