package com.hazy.puppycam.camera

import android.graphics.Matrix
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.os.Handler
import org.webrtc.GlShader
import org.webrtc.GlUtil
import org.webrtc.RendererCommon
import org.webrtc.TextureBufferImpl
import org.webrtc.VideoFrame
import org.webrtc.YuvConverter
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.pow

/**
 * GPU half of night mode. Brightens each frame and blends it with the previous one where nothing moves,
 * which removes most of the sensor noise. Also measures how bright the picture is.
 * Everything here runs on the camera's GL thread.
 */
class LowLight(private val handler: Handler, private val yuv: YuvConverter) {
    private class Target(val tex: Int, val fbo: Int) { var users = 0 }

    private val quad = GlUtil.createFloatBuffer(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f))
    private val uv = GlUtil.createFloatBuffer(floatArrayOf(0f, 0f, 1f, 0f, 0f, 1f, 1f, 1f))
    private val lift = GlShader(VERTEX, LIFT)
    private val plain = GlShader(VERTEX, PLAIN)
    private val pool = ArrayList<Target>()
    private val retired = ArrayList<Target>()
    private var w = 0
    private var h = 0
    private var prev: Target? = null
    private val probe = target(PW, PH)
    private val pixels = ByteBuffer.allocateDirect(PW * PH * 4).order(ByteOrder.nativeOrder())
    private var dead = false

    /** Returns null when every buffer is still in use downstream; the frame is skipped then. */
    fun process(src: VideoFrame.TextureBuffer, outW: Int, outH: Int, gain: Float, blend: Float): VideoFrame.TextureBuffer? {
        if (outW != w || outH != h) { forget(); w = outW; h = outH }
        val t = pool.firstOrNull { it.users == 0 && it !== prev }
            ?: if (pool.size < 8) target(w, h).also { pool += it } else return null
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, t.fbo)
        GLES20.glViewport(0, 0, w, h)
        draw(lift, src) {
            GLES20.glActiveTexture(GLES20.GL_TEXTURE1)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, prev?.tex ?: 0)
            GLES20.glUniform1i(lift.getUniformLocation("prev"), 1)
            GLES20.glUniform1f(lift.getUniformLocation("gain"), gain)
            GLES20.glUniform1f(lift.getUniformLocation("blend"), if (prev == null) 0f else blend)
        }
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
        GLES20.glFlush()
        prev = t
        t.users++
        return TextureBufferImpl(w, h, VideoFrame.TextureBuffer.Type.RGB, t.tex, Matrix(), handler, yuv) {
            handler.post { t.users--; sweep() }
        }
    }

    /** Average brightness, 0 to 1 in linear light, before any boost. */
    fun brightness(src: VideoFrame.TextureBuffer): Float {
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, probe.fbo)
        GLES20.glViewport(0, 0, PW, PH)
        draw(plain, src) {}
        pixels.rewind()
        GLES20.glReadPixels(0, 0, PW, PH, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, pixels)
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
        var sum = 0.0
        for (i in 0 until PW * PH) {
            val r = pixels.get(i * 4).toInt() and 255; val g = pixels.get(i * 4 + 1).toInt() and 255; val b = pixels.get(i * 4 + 2).toInt() and 255
            sum += ((.2126 * r + .7152 * g + .0722 * b) / 255).pow(2.2)
        }
        return (sum / (PW * PH)).toFloat()
    }

    /** Drop the history, for example when the view moves or night mode ends. */
    fun forget() { prev = null; retired += pool; pool.clear(); w = 0; h = 0; sweep() }
    fun cutHistory() { prev = null }

    fun release() { dead = true; forget(); lift.release(); plain.release(); free(probe) }

    private fun sweep() { retired.removeAll { t -> (t.users == 0).also { if (it) free(t) } } }
    private fun free(t: Target) { GLES20.glDeleteTextures(1, intArrayOf(t.tex), 0); GLES20.glDeleteFramebuffers(1, intArrayOf(t.fbo), 0) }

    private fun draw(s: GlShader, src: VideoFrame.TextureBuffer, setup: () -> Unit) {
        s.useProgram()
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, src.textureId)
        GLES20.glUniform1i(s.getUniformLocation("cam"), 0)
        GLES20.glUniformMatrix4fv(s.getUniformLocation("m"), 1, false, RendererCommon.convertMatrixFromAndroidGraphicsMatrix(src.transformMatrix), 0)
        setup()
        s.setVertexAttribArray("pos", 2, quad)
        s.setVertexAttribArray("uvIn", 2, uv)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, 0)
    }

    private fun target(w: Int, h: Int): Target {
        val tex = GlUtil.generateTexture(GLES20.GL_TEXTURE_2D)
        GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, w, h, 0, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, 0)
        val f = IntArray(1); GLES20.glGenFramebuffers(1, f, 0)
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, f[0])
        GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0, GLES20.GL_TEXTURE_2D, tex, 0)
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
        return Target(tex, f[0])
    }

    private companion object {
        const val PW = 32
        const val PH = 24
        const val VERTEX = """
            attribute vec4 pos; attribute vec4 uvIn; uniform mat4 m; varying vec2 tc; varying vec2 uv;
            void main() { gl_Position = pos; tc = (m * vec4(uvIn.xy, 0.0, 1.0)).xy; uv = uvIn.xy; }"""
        const val PLAIN = """#extension GL_OES_EGL_image_external : require
            precision mediump float; varying vec2 tc; varying vec2 uv; uniform samplerExternalOES cam;
            void main() { gl_FragColor = vec4(texture2D(cam, tc).rgb, 1.0); }"""
        const val LIFT = """#extension GL_OES_EGL_image_external : require
            precision highp float; varying vec2 tc; varying vec2 uv;
            uniform samplerExternalOES cam; uniform sampler2D prev; uniform float gain; uniform float blend;
            const vec3 L = vec3(0.2126, 0.7152, 0.0722);
            void main() {
              vec3 c = pow(texture2D(cam, tc).rgb, vec3(2.2)) * gain;
              float y = dot(c, L);
              // Roll highlights off instead of clipping them, and calm the colour noise that gain brings up.
              c *= (1.0 + y / 4.0) / (1.0 + y);
              float g = dot(c, L);
              c = mix(vec3(g), c, clamp(1.15 - gain * 0.06, 0.55, 1.0));
              c = pow(clamp(c, 0.0, 1.0), vec3(1.0 / 2.2));
              vec3 p = texture2D(prev, uv).rgb;
              float d = abs(dot(c, L) - dot(p, L));
              gl_FragColor = vec4(mix(c, p, blend * (1.0 - smoothstep(0.08, 0.25, d))), 1.0);
            }"""
    }
}

/**
 * Exposure half of night mode. Normal auto exposure stops at about 1/10 s; in the dark this takes over
 * with longer exposures first and GPU gain second, and hands back when there is light again.
 */
class NightExposure(private val canManual: Boolean, private val maxIso: Int) {
    enum class Mode { OFF, AUTO, ON }
    var mode = Mode.AUTO
    var manual = false; private set
    var exposureNs = 100_000_000L; private set
    val iso get() = maxIso
    var gain = 1f; private set
    val active get() = manual || gain > 1.15f
    private var darkTicks = 0

    fun reset() { manual = false; gain = 1f; darkTicks = 0 }

    /** Call about twice a second. [light] is linear brightness before gain. Returns true when the camera request must change. */
    fun tick(light: Float, aeSaturated: Boolean): Boolean {
        if (mode == Mode.OFF) { val was = manual; reset(); return was }
        val strong = mode == Mode.ON
        val target = if (strong) .17f else .12f
        val maxExp = if (strong) 250_000_000L else 160_000_000L
        val maxGain = if (strong) 6f else 4f
        val ratio = (target / (light * gain).coerceAtLeast(.0005f)).coerceIn(.6f, 1.7f)

        if (!manual) {
            val dark = aeSaturated && light < target * .6f
            darkTicks = if (dark) darkTicks + 1 else 0
            if (canManual && darkTicks >= 2) { manual = true; exposureNs = 100_000_000L; return true }
            // Without manual control (front camera) the GPU does all of it.
            if (!canManual) gain = if (aeSaturated) settle(gain, ratio).coerceIn(1f, maxGain * 1.3f) else (gain * .8f).coerceAtLeast(1f)
            else gain = 1f
            return false
        }

        if (ratio in .85f..1.18f) return false
        val before = exposureNs
        if (ratio > 1) {
            if (exposureNs < maxExp) exposureNs = (exposureNs * ratio).toLong().coerceAtMost(maxExp)
            else gain = settle(gain, ratio).coerceAtMost(maxGain)
        } else {
            if (gain > 1f) gain = settle(gain, ratio).coerceAtLeast(1f)
            else exposureNs = (exposureNs * ratio).toLong()
            if (exposureNs < 45_000_000L) { reset(); return true }
        }
        if (exposureNs > maxExp) exposureNs = maxExp
        return before != exposureNs
    }
    private fun settle(v: Float, ratio: Float) = v * (1 + (ratio - 1) * .6f)
}
