/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.portalinstaller.data.calls

import java.util.concurrent.ConcurrentHashMap
import org.webrtc.VideoFrame
import org.webrtc.VideoSink

/** Hands frames to whichever renderer is showing now (or drops them). Only the renderer's own view sets and clears [target]. */
class ForwardingSink : VideoSink {
    @Volatile var target: VideoSink? = null
    override fun onFrame(frame: VideoFrame) { target?.onFrame(frame) }
}

/**
 * One sink per Portal, by session id, and the same one for the whole call, also when that Portal leaves and comes back: a view
 * that shows it never has to be told again. There is no "current" Portal here, so nothing can take a view's picture away and
 * one Portal's picture can't appear under another's name.
 */
class PeerPictures {
    private val sinks = ConcurrentHashMap<String, ForwardingSink>()

    fun of(peer: String): ForwardingSink = sinks.getOrPut(peer) { ForwardingSink() }

    /** The call is over: no renderer is held any longer. */
    fun clear() = sinks.values.forEach { it.target = null }
}
