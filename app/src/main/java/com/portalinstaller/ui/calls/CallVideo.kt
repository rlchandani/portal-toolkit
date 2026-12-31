/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.portalinstaller.ui.calls

import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import com.portalinstaller.data.calls.PhoneCallMedia
import org.webrtc.RendererCommon
import org.webrtc.SurfaceViewRenderer

/**
 * The picture of one Portal ([peer]), or this phone's own (null) for as long as it is composed. The own picture is stacked above
 * the Portal's SurfaceView and mirrored like a mirror. Another peer or another call gets a new renderer, so the last picture of
 * the one before never stands under a new name.
 */
@Composable
internal fun CallVideo(media: PhoneCallMedia, peer: String?, modifier: Modifier = Modifier) {
    val sink = if (peer == null) media.local else media.remote(peer)
    key(sink) {
        AndroidView(
            factory = { ctx ->
                SurfaceViewRenderer(ctx).apply {
                    init(media.egl.eglBaseContext, null)
                    setScalingType(RendererCommon.ScalingType.SCALE_ASPECT_FILL)
                    setEnableHardwareScaler(true)
                    if (peer == null) { setMirror(true); setZOrderMediaOverlay(true) }
                    sink.target = this
                }
            },
            modifier = modifier,
            onRelease = { view ->
                if (sink.target === view) sink.target = null
                view.release()
            },
        )
    }
}
