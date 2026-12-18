package com.hazy.puppycam.camera

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Matrix
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.SessionConfiguration
import android.os.Build
import android.util.Log
import android.util.Range
import android.view.OrientationEventListener
import android.view.Surface
import org.webrtc.EglBase
import org.webrtc.SurfaceTextureHelper
import org.webrtc.TextureBufferImpl
import org.webrtc.VideoFrame
import org.webrtc.YuvConverter
import kotlin.math.abs
import kotlin.math.max

data class Quality(val capW: Int, val capH: Int, val outW: Int, val outH: Int, val fps: Int, val bitrate: Int) {
    companion object {
        // 4:3 uses the whole sensor, so the widest view of the room.
        fun of(name: String) = when (name) {
            "saver" -> Quality(1280, 960, 640, 480, 15, 600_000)
            "high" -> Quality(1920, 1440, 1920, 1440, 30, 5_000_000)
            else -> Quality(1920, 1440, 1280, 960, 24, 2_200_000)
        }
    }
}

/**
 * The tablet camera, used directly through Camera2 so that zoom, light and exposure are all ours.
 * Frames go to [onFrame] on the camera thread. Safe to call from any thread.
 */
@SuppressLint("MissingPermission")
class CamSource(
    ctx: Context, egl: EglBase.Context,
    private val onFrame: (VideoFrame) -> Unit,
    private val onNight: (Boolean) -> Unit,
    private val onProblem: (String) -> Unit,
) {
    private val cm = ctx.getSystemService(CameraManager::class.java)
    private val helper = SurfaceTextureHelper.create("camera", egl)
    private val h = helper.handler
    private val yuv = YuvConverter()
    private var lowLight: LowLight? = null

    private var wanted = false
    private var facing = "back"
    private var q = Quality.of("auto")
    private var zoom = 1f; private var cx = .5f; private var cy = .5f
    private var torch = 0
    private var nightMode = NightExposure.Mode.AUTO

    private var device: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var builder: CaptureRequest.Builder? = null
    private var surface: Surface? = null
    private var chars: CameraCharacteristics? = null
    private var night = NightExposure(false, 800)
    private var opening = false
    private var epoch = 0
    private var failing = false

    // What the picture shows right now; glides towards the requested view.
    private var vz = 1f; private var vx = .5f; private var vy = .5f
    private var halZoom = 1f
    private var shownHalZoom = 1f
    private var aeSaturated = false
    private var lastTick = 0L
    private var nightShown = false
    private var orientation = 0
    private val tilt = object : OrientationEventListener(ctx) {
        override fun onOrientationChanged(deg: Int) {
            if (deg == ORIENTATION_UNKNOWN) return
            val d = abs(((deg - orientation + 540) % 360) - 180)
            if (d > 60) orientation = (deg + 45) / 90 * 90 % 360
        }
    }

    data class Caps(val maxZoom: Float, val torchMax: Int)
    fun caps(facing: String): Caps {
        val c = cm.getCameraCharacteristics(idOf(facing))
        // The light is the back flash whichever camera is filming: it works as a lamp on its own.
        val back = cm.getCameraCharacteristics(idOf("back"))
        return Caps(c[CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE]?.upper ?: 1f, if (back[CameraCharacteristics.FLASH_INFO_AVAILABLE] == true) lampLevels(back) else 0)
    }
    private fun lampLevels(c: CameraCharacteristics) =
        if (Build.VERSION.SDK_INT >= 33) (c[CameraCharacteristics.FLASH_INFO_STRENGTH_MAXIMUM_LEVEL] ?: 1).coerceAtLeast(1) else 1

    /**
     * With no camera session open, the flash is driven as a flashlight, so it can light the room with the camera off.
     * While a session runs, the session's own request keeps it on (see push()).
     */
    private var lampOn = false
    private fun lamp(retry: Int = 3) {
        val id = runCatching { idOf("back") }.getOrNull() ?: return
        val filming = device != null || opening
        val want = torch > 0 && (!filming || facing != "back")
        try {
            if (want) {
                val c = cm.getCameraCharacteristics(id)
                if (Build.VERSION.SDK_INT >= 33 && lampLevels(c) > 1) cm.turnOnTorchWithStrengthLevel(id, torch.coerceIn(1, lampLevels(c)))
                else cm.setTorchMode(id, true)
                lampOn = true
            } else if (lampOn && (!filming || facing != "back")) { cm.setTorchMode(id, false); lampOn = false }
            // Filming with the back camera: the session owns the flash and turns it off with its own request.
            else if (filming) lampOn = false
        } catch (e: Exception) {
            // Right after the camera closes the flash can still be busy for a moment.
            if (retry > 0) h.postDelayed({ lamp(retry - 1) }, 400) else Log.w(TAG, "lamp", e)
        }
    }
    private fun torchLevels(c: CameraCharacteristics) =
        if (Build.VERSION.SDK_INT >= 35) (c[CameraCharacteristics.FLASH_TORCH_STRENGTH_MAX_LEVEL] ?: 1).coerceAtLeast(1) else 1
    private fun idOf(facing: String): String {
        val want = if (facing == "front") CameraCharacteristics.LENS_FACING_FRONT else CameraCharacteristics.LENS_FACING_BACK
        return cm.cameraIdList.firstOrNull { cm.getCameraCharacteristics(it)[CameraCharacteristics.LENS_FACING] == want } ?: cm.cameraIdList.first()
    }

    fun start() = h.post { if (!wanted) { wanted = true; tilt.enable(); open() } }
    fun stop() = h.post { wanted = false; failing = false; tilt.disable(); close() }
    fun release() { h.post { torch = 0; if (lampOn) runCatching { cm.setTorchMode(idOf("back"), false) }; lampOn = false }; stop(); h.post { lowLight?.release(); lowLight = null; yuv.release() }; helper.dispose() }

    fun configure(facing: String, quality: String, zoom: Float, cx: Float, cy: Float, torch: Int, night: String) = h.post {
        val nq = Quality.of(quality)
        val reopen = facing != this.facing || nq.capW != q.capW
        val refps = nq.fps != q.fps
        val newTorch = torch != this.torch
        val mode = NightExposure.Mode.valueOf(night.uppercase())
        val newNight = mode != nightMode
        if (facing != this.facing) { vz = 1f; vx = .5f; vy = .5f }
        this.facing = facing; q = nq; this.zoom = zoom; this.cx = cx; this.cy = cy; this.torch = torch; nightMode = mode; this.night.mode = mode
        if (newTorch || reopen) lamp()
        if (!wanted) return@post
        if (reopen) { close(); open() }
        else if (refps || newTorch || newNight) push()
    }

    private fun open() {
        if (device != null || opening) return
        // Hand the flash over to the camera session.
        if (lampOn && facing == "back") { runCatching { cm.setTorchMode(idOf("back"), false) }; lampOn = false }
        opening = true
        val mine = ++epoch
        try {
            val id = idOf(facing)
            val c = cm.getCameraCharacteristics(id); chars = c
            val manual = c[CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES]?.contains(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR) == true
            night = NightExposure(manual, c[CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE]?.upper ?: 800).also { it.mode = nightMode }
            halZoom = 1f; shownHalZoom = 1f; lastTick = 0
            val sizes = c[CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP]!!.getOutputSizes(SurfaceTexture::class.java)
            val size = sizes.filter { abs(it.width * 3 - it.height * 4) < 16 }.minByOrNull { abs(it.width - q.capW) } ?: sizes.minBy { abs(it.width - q.capW) }
            helper.setTextureSize(size.width, size.height)
            helper.startListening(::frame)
            surface = Surface(helper.surfaceTexture)
            cm.openCamera(id, object : CameraDevice.StateCallback() {
                override fun onOpened(d: CameraDevice) {
                    opening = false
                    if (mine != epoch || !wanted) return d.close()
                    device = d; session(d, mine)
                }
                override fun onDisconnected(d: CameraDevice) { d.close(); if (mine == epoch) lost("Another app is using the camera. Trying again.") }
                override fun onError(d: CameraDevice, error: Int) { d.close(); if (mine == epoch) lost("The camera stopped (error $error). Trying again.") }
            }, h)
        } catch (e: Exception) { Log.w(TAG, "open", e); lost("The camera could not be opened. Trying again.") }
    }

    private fun lost(why: String) {
        opening = false; close()
        if (!wanted) return
        // It retries every 3 s; say so once, and once more when it is back.
        if (!failing) { failing = true; onProblem(why) }
        val mine = epoch
        h.postDelayed({ if (wanted && mine == epoch) open() }, 3000)
    }

    private fun session(d: CameraDevice, mine: Int) {
        val s = surface ?: return
        builder = d.createCaptureRequest(CameraDevice.TEMPLATE_RECORD).apply { addTarget(s) }
        d.createCaptureSession(SessionConfiguration(SessionConfiguration.SESSION_REGULAR, listOf(OutputConfiguration(s)), { h.post(it) }, object : CameraCaptureSession.StateCallback() {
            override fun onConfigured(cs: CameraCaptureSession) {
                if (mine != epoch) return
                session = cs; push()
                if (failing) { failing = false; onProblem("The camera is working again.") }
            }
            override fun onConfigureFailed(cs: CameraCaptureSession) { if (mine == epoch) lost("The camera did not start. Trying again.") }
        }))
    }

    private fun push() {
        val b = builder ?: return; val c = chars ?: return; val cs = session ?: return
        b.set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
        val af = c[CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES] ?: intArrayOf()
        if (CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO in af) b.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO)
        b.set(CaptureRequest.CONTROL_ZOOM_RATIO, halZoom)
        b.set(CaptureRequest.NOISE_REDUCTION_MODE, if (night.active) CaptureRequest.NOISE_REDUCTION_MODE_HIGH_QUALITY else CaptureRequest.NOISE_REDUCTION_MODE_FAST)
        val light = torch > 0 && c[CameraCharacteristics.FLASH_INFO_AVAILABLE] == true
        b.set(CaptureRequest.FLASH_MODE, if (light) CaptureRequest.FLASH_MODE_TORCH else CaptureRequest.FLASH_MODE_OFF)
        if (light && Build.VERSION.SDK_INT >= 35 && torchLevels(c) > 1) b.set(CaptureRequest.FLASH_STRENGTH_LEVEL, torch.coerceIn(1, torchLevels(c)))
        if (night.manual) {
            b.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_OFF)
            b.set(CaptureRequest.SENSOR_EXPOSURE_TIME, night.exposureNs)
            b.set(CaptureRequest.SENSOR_FRAME_DURATION, night.exposureNs + 1_000_000)
            b.set(CaptureRequest.SENSOR_SENSITIVITY, night.iso)
        } else {
            b.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
            b.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, fpsRange(c))
        }
        try {
            cs.setRepeatingRequest(b.build(), object : CameraCaptureSession.CaptureCallback() {
                override fun onCaptureCompleted(s: CameraCaptureSession, r: CaptureRequest, res: TotalCaptureResult) {
                    res[CaptureResult.CONTROL_ZOOM_RATIO]?.let { shownHalZoom = it }
                    val iso = res[CaptureResult.SENSOR_SENSITIVITY]; val exp = res[CaptureResult.SENSOR_EXPOSURE_TIME]
                    val topIso = c[CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE]?.upper
                    aeSaturated = if (iso != null && exp != null && topIso != null) iso >= topIso * .45f && exp >= 30_000_000L else true
                }
            }, h)
        } catch (e: Exception) { Log.w(TAG, "request", e) }
    }

    /** The range that tops out at our frame rate but may slow down the most, so auto exposure can gather light. */
    private fun fpsRange(c: CameraCharacteristics): Range<Int> {
        val all = c[CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES]!!
        val top = all.map { it.upper }.filter { it <= q.fps }.maxOrNull() ?: all.minOf { it.upper }
        val fit = all.filter { it.upper == top }
        return if (nightMode == NightExposure.Mode.OFF) fit.minBy { abs(it.lower - 15) } else fit.minBy { it.lower }
    }

    private fun close() {
        epoch++; opening = false
        helper.stopListening()
        session = null; builder = null
        runCatching { device?.close() }; device = null
        surface?.release(); surface = null
        lowLight?.forget()
        if (nightShown) { nightShown = false; onNight(false) }
        // The camera is off now: keep the room lit if the light was on.
        if (torch > 0) h.postDelayed({ if (device == null && !opening) lamp() }, 300)
    }

    private fun frame(raw: VideoFrame) {
        val c = chars ?: return
        val front = c[CameraCharacteristics.LENS_FACING] == CameraCharacteristics.LENS_FACING_FRONT
        val sensor = c[CameraCharacteristics.SENSOR_ORIENTATION] ?: 0
        val rotation = (if (front) sensor - orientation + 360 else sensor + orientation) % 360

        // Android pre-rotates (and mirrors) camera textures; undo that, WebRTC carries the rotation itself.
        val fix = Matrix().apply {
            preTranslate(.5f, .5f); if (front) preScale(-1f, 1f); preRotate(-sensor.toFloat()); preTranslate(-.5f, -.5f)
        }
        val buf = (raw.buffer as TextureBufferImpl).applyTransformMatrix(fix, raw.buffer.width, raw.buffer.height)

        // Glide to the requested view, so pinches arriving a few times a second still look smooth.
        val moving = abs(vz - zoom) > .004f || abs(vx - cx) > .0015f || abs(vy - cy) > .0015f
        if (moving) { vz += (zoom - vz) * .35f; vx += (cx - vx) * .35f; vy += (cy - vy) * .35f } else { vz = zoom; vx = cx; vy = cy }
        val half = .5f / vz
        val ux = vx.coerceIn(half, 1 - half); val uy = vy.coerceIn(half, 1 - half)
        // From the upright picture into sensor coordinates.
        val (bx, by) = when (rotation) { 90 -> uy to 1 - ux; 180 -> 1 - ux to 1 - uy; 270 -> 1 - uy to ux; else -> ux to uy }

        // The lens crop is always centred: zoom it as far as the wanted window allows (real sensor detail), crop the rest here.
        val maxZ = c[CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE]?.upper ?: 1f
        val reach = max(abs(bx - .5f), abs(by - .5f)) + half
        val wantHal = (.5f / reach).coerceIn(1f, maxZ)
        if (abs(wantHal - halZoom) > halZoom * .02f || (!moving && wantHal != halZoom)) { halZoom = wantHal; push() }

        val z = shownHalZoom
        val w = buf.width; val hh = buf.height
        val cw = (w * 2 * half * z).toInt().coerceIn(16, w); val ch = (hh * 2 * half * z).toInt().coerceIn(16, hh)
        val x = (((bx - .5f) * z + .5f) * w - cw / 2f).toInt().coerceIn(0, w - cw)
        val y = (((by - .5f) * z + .5f) * hh - ch / 2f).toInt().coerceIn(0, hh - ch)
        val view = buf.cropAndScale(x, y, cw, ch, q.outW, q.outH) as VideoFrame.TextureBuffer
        buf.release()

        val now = System.nanoTime()
        if (now - lastTick > 450_000_000L) {
            val first = lastTick == 0L
            lastTick = now
            if (!first && nightMode != NightExposure.Mode.OFF || night.active) {
                val ll = lowLight ?: LowLight(h, yuv).also { lowLight = it }
                if (night.tick(ll.brightness(view), aeSaturated)) push()
                if (night.active != nightShown) { nightShown = night.active; onNight(nightShown) }
            } else if (nightShown) { nightShown = false; onNight(false) }
        }

        val out: VideoFrame.Buffer = if (night.active) {
            val ll = lowLight ?: LowLight(h, yuv).also { lowLight = it }
            if (moving) ll.cutHistory()
            val lit = ll.process(view, q.outW, q.outH, night.gain, if (night.gain > 1.5f) .7f else .5f)
            view.release()
            lit ?: return
        } else view
        val f = VideoFrame(out, rotation, raw.timestampNs)
        onFrame(f)
        f.release()
    }

    private companion object { const val TAG = "PuppyCam" }
}
