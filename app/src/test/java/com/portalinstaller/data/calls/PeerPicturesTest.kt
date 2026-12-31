/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.portalinstaller.data.calls

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import org.mockito.Mockito.mock
import org.webrtc.VideoFrame
import org.webrtc.VideoSink

/** Each Portal's picture reaches its own view, for the whole call. */
class PeerPicturesTest {
    private class View : VideoSink {
        var frames = 0
        override fun onFrame(frame: VideoFrame) { frames++ }
    }

    private val pictures = PeerPictures()
    private val frame = mock(VideoFrame::class.java)

    private fun live(portal: String) = PhoneCall("c1", PortalRef(portal, "p-$portal", portal), CallDirection.INCOMING, video = true,
        phase = PhonePhase.LIVE, phaseSinceMs = NOW, cameraOn = true, connectedMs = NOW)

    @Test fun aHundredTicksKeepTheView() {
        val view = View()
        var state = PhoneCallState(call = live("kitchen"))
        pictures.of("kitchen").target = view
        repeat(100) { n ->
            state = PhoneCallMachine.reduce(state, PhoneCallEvent.Tick(NOW + n * 500L)).state
            val shown = pictures.of(checkNotNull(state.call).portal.sessionId)
            assertSame(view, shown.target)
            shown.onFrame(frame)
        }
        assertEquals(100, view.frames)
    }

    @Test fun onePortalsPictureNeverReachesAnothersView() {
        val kitchen = View()
        val office = View()
        pictures.of("kitchen").target = kitchen
        pictures.of("office").target = office
        pictures.of("office").onFrame(frame)
        assertEquals(0 to 1, kitchen.frames to office.frames)
    }

    @Test fun aPortalWithoutAViewIsDroppedAndAViewThatComesLaterGetsTheNextFrame() {
        pictures.of("kitchen").onFrame(frame)
        val view = View()
        pictures.of("kitchen").target = view
        pictures.of("kitchen").onFrame(frame)
        assertEquals(1, view.frames)
    }

    @Test fun afterTheCallNoViewIsHeld() {
        pictures.of("kitchen").target = View()
        pictures.of("office").target = View()
        pictures.clear()
        assertNull(pictures.of("kitchen").target)
        assertNull(pictures.of("office").target)
    }

    private companion object { const val NOW = 1_000L }
}
