package com.hazy.puppycam.camera

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import org.webrtc.EglBase
import org.webrtc.GlRectDrawer
import org.webrtc.VideoFrame
import org.webrtc.VideoFrameDrawer
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** Writes one MP4 (H.264 + AAC) from the same frames and samples the viewers get. */
class Recorder(private val file: File, private val egl: EglBase.Context, private val bitrate: Int) {
    private val thread = HandlerThread("recorder").apply { start() }
    private val h = Handler(thread.looper)
    private var muxer: MediaMuxer? = null
    private var video: MediaCodec? = null
    private var audio: MediaCodec? = null
    private var gl: EglBase? = null
    private val drawer = VideoFrameDrawer()
    private val rect = GlRectDrawer()
    private var vTrack = -1; private var aTrack = -1
    private var started = false
    private var w = 0; private var ht = 0
    private var t0 = 0L
    private var audioPts = -1L
    private var lastVideoPts = -1L
    private val info = MediaCodec.BufferInfo()
    private val pending = AtomicInteger()
    @Volatile private var closed = false
    @Volatile var failed = false; private set
    val startedAt = System.currentTimeMillis()

    fun frame(f: VideoFrame) {
        if (closed || pending.get() > 2) return
        f.retain(); pending.incrementAndGet()
        h.post { pending.decrementAndGet(); try { if (!failed) draw(f) } catch (e: Exception) { fail(e) } finally { f.release() } }
    }

    private fun draw(f: VideoFrame) {
        if (video == null) begin(f.rotatedWidth, f.rotatedHeight)
        val now = System.nanoTime()
        if (t0 == 0L) t0 = now
        val pts = now - t0
        if (pts <= lastVideoPts) return
        lastVideoPts = pts
        val g = gl!!
        g.makeCurrent()
        android.opengl.GLES20.glClearColor(0f, 0f, 0f, 1f)
        android.opengl.GLES20.glClear(android.opengl.GLES20.GL_COLOR_BUFFER_BIT)
        // If the tablet is turned mid-clip the picture is fitted with bars rather than stretched.
        val s = minOf(w / f.rotatedWidth.toFloat(), ht / f.rotatedHeight.toFloat())
        val dw = (f.rotatedWidth * s).toInt(); val dh = (f.rotatedHeight * s).toInt()
        drawer.drawFrame(f, rect, null, (w - dw) / 2, (ht - dh) / 2, dw, dh)
        g.swapBuffers(pts)
        drain(video!!, true)
    }

    private fun begin(fw: Int, fh: Int) {
        w = fw; ht = fh
        video = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC).apply {
            configure(MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, w, ht).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                setInteger(MediaFormat.KEY_BIT_RATE, bitrate); setInteger(MediaFormat.KEY_FRAME_RATE, 24); setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2)
            }, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            gl = EglBase.create(egl, EglBase.CONFIG_RECORDABLE).also { it.createSurface(createInputSurface()); it.makeCurrent() }
            start()
        }
        audio = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC).apply {
            configure(MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, RATE, 1).apply {
                setInteger(MediaFormat.KEY_BIT_RATE, 96_000); setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 32768)
            }, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            start()
        }
        muxer = MediaMuxer(file.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
    }

    fun samples(pcm: ShortArray, len: Int, rate: Int) {
        if (closed) return
        val copy = to48k(pcm, len, rate)
        h.post { try { if (!failed) encode(copy) } catch (e: Exception) { fail(e) } }
    }

    private fun encode(pcm: ShortArray) {
        val a = audio ?: return
        if (t0 == 0L) return
        val length = pcm.size * 1_000_000L / RATE
        val clock = (System.nanoTime() - t0) / 1000 - length
        // Count samples for smooth audio, but follow the clock after a gap (the microphone changes hands when a call starts).
        if (audioPts < 0 || clock - audioPts > 250_000) audioPts = maxOf(clock, audioPts, 0)
        val i = a.dequeueInputBuffer(20_000)
        if (i >= 0) {
            val b = a.getInputBuffer(i)!!
            b.asShortBuffer().put(pcm)
            a.queueInputBuffer(i, 0, pcm.size * 2, audioPts, 0)
        }
        audioPts += length
        drain(a, false)
    }

    private fun drain(c: MediaCodec, isVideo: Boolean, untilEnd: Boolean = false) {
        val deadline = System.nanoTime() + 2_000_000_000L
        while (true) {
            val i = c.dequeueOutputBuffer(info, if (untilEnd) 10_000 else 0)
            if (i == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                val t = muxer!!.addTrack(c.outputFormat)
                if (isVideo) vTrack = t else aTrack = t
                if (vTrack >= 0 && aTrack >= 0 && !started) {
                    muxer!!.start(); started = true
                    // Frames before this were dropped, the first keyframe with them; without a new one the clip opens grey.
                    runCatching { video?.setParameters(android.os.Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0) }) }
                }
            } else if (i >= 0) {
                if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0 && started) muxer!!.writeSampleData(if (isVideo) vTrack else aTrack, c.getOutputBuffer(i)!!, info)
                c.releaseOutputBuffer(i, false)
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
            } else if (!untilEnd || System.nanoTime() > deadline) return
        }
    }

    private fun fail(e: Exception) { failed = true; Log.e("PuppyCam", "recorder", e) }

    /** Finishes the file. Blocks for a moment, so not for the main thread. Returns false if nothing usable was written. */
    fun finish(): Boolean {
        closed = true
        val done = CountDownLatch(1)
        h.post {
            try {
                if (!failed && started) {
                    video!!.signalEndOfInputStream(); drain(video!!, true, true)
                    val a = audio!!; val i = a.dequeueInputBuffer(100_000)
                    if (i >= 0) { a.queueInputBuffer(i, 0, 0, maxOf(audioPts, 0), MediaCodec.BUFFER_FLAG_END_OF_STREAM); drain(a, false, true) }
                    muxer!!.stop()
                } else failed = true
            } catch (e: Exception) { fail(e) }
            runCatching { gl?.makeCurrent(); drawer.release(); rect.release() }
            runCatching { gl?.release() }
            runCatching { video?.stop() }; runCatching { video?.release() }
            runCatching { audio?.stop() }; runCatching { audio?.release() }
            runCatching { muxer?.release() }
            done.countDown()
        }
        done.await(8, TimeUnit.SECONDS)
        thread.quitSafely()
        if (failed) file.delete()
        return !failed
    }

    companion object {
        const val RATE = 48_000
        fun to48k(pcm: ShortArray, len: Int, rate: Int): ShortArray {
            if (rate == RATE) return pcm.copyOf(len)
            val n = (len.toLong() * RATE / rate).toInt()
            return ShortArray(n) { i ->
                val p = i.toDouble() * rate / RATE; val k = p.toInt(); val f = p - k
                val a = pcm[k.coerceAtMost(len - 1)]; val b = pcm[(k + 1).coerceAtMost(len - 1)]
                (a + (b - a) * f).toInt().toShort()
            }
        }
    }
}
