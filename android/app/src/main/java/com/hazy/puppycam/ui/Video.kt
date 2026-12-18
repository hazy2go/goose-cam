package com.hazy.puppycam.ui

import android.graphics.Bitmap
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import org.webrtc.EglBase
import org.webrtc.RendererCommon
import org.webrtc.SurfaceViewRenderer
import org.webrtc.VideoSink
import org.webrtc.VideoTrack

class Snapper { var take: (((Bitmap) -> Unit) -> Unit)? = null }

/** Shows a WebRTC track, or any source that accepts sinks (the tablet's own preview). */
@Composable
fun VideoSurface(egl: EglBase.Context, track: VideoTrack?, modifier: Modifier = Modifier, attach: ((VideoSink) -> Unit)? = null, detach: ((VideoSink) -> Unit)? = null, snapper: Snapper? = null, fill: Boolean = false) {
    val ctx = LocalContext.current
    val view = remember {
        SurfaceViewRenderer(ctx).apply {
            init(egl, null)
            setEnableHardwareScaler(true)
        }
    }
    view.setScalingType(if (fill) RendererCommon.ScalingType.SCALE_ASPECT_FILL else RendererCommon.ScalingType.SCALE_ASPECT_FIT)
    DisposableEffect(track, attach) {
        track?.addSink(view); attach?.invoke(view)
        snapper?.take = { got -> view.addFrameListener({ b -> view.post { got(b) } }, 1f) }
        onDispose { runCatching { track?.removeSink(view) }; detach?.invoke(view); snapper?.take = null; view.clearImage() }
    }
    DisposableEffect(Unit) { onDispose { view.release() } }
    AndroidView({ view }, modifier)
}
