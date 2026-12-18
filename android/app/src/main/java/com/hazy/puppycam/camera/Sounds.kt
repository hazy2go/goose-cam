package com.hazy.puppycam.camera

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import kotlin.concurrent.thread
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin
import kotlin.random.Random

/** Small sounds the tablet can play to the puppy. All made here, no files. */
class Sounds(private val onChange: (String?) -> Unit) {
    @Volatile private var run = 0
    @Volatile var playing: String? = null; private set

    fun play(name: String) {
        val seconds = when (name) { "whistle" -> 2; "squeak" -> 2; "heartbeat" -> 600; "hush" -> 600; else -> return }
        val mine = ++run
        playing = name; onChange(name)
        thread(name = "sound") {
            val size = RATE / 5
            val track = AudioTrack.Builder()
                .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
                .setAudioFormat(AudioFormat.Builder().setSampleRate(RATE).setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                .setBufferSizeInBytes(size * 4).build()
            try {
                track.play()
                val buf = ShortArray(size); val total = seconds.toLong() * RATE; var t = 0L
                var phase = 0.0; var brown = 0.0
                while (t < total && run == mine) {
                    for (i in 0 until size) {
                        val s = t.toDouble() / RATE
                        val v = when (name) {
                            "whistle" -> { // two rising calls
                                val u = s % 1.0; val f = if (u < .18) 1500.0 else 1500 + (u - .18) * 2600
                                phase += 2 * PI * f / RATE
                                if (u < .62) sin(phase) * .55 * minOf(1.0, u * 40, (.62 - u) * 25).coerceAtLeast(0.0) else 0.0
                            }
                            "squeak" -> {
                                val u = s % .42; phase += 2 * PI * (1900 + 900 * sin(PI * u / .2)) / RATE
                                if (u < .2) (sin(phase) + .35 * sin(2 * phase)) * .4 * sin(PI * u / .2) else 0.0
                            }
                            "heartbeat" -> { // 62 beats a minute, low enough to feel
                                val u = s % .97
                                fun thump(d: Double) = if (d < 0) 0.0 else sin(2 * PI * 85 * d) * exp(-d * 16)
                                (thump(u) + .7 * thump(u - .28)) * .85
                            }
                            else -> { brown = (brown + Random.nextDouble(-1.0, 1.0) * .02) / 1.004; brown * 3.2 * (0.85 + .15 * sin(2 * PI * s / 9)) }
                        }
                        val fade = minOf(1.0, s * 5, (seconds - s) * 5)
                        buf[i] = (v * fade * 30000).toInt().coerceIn(-32767, 32767).toShort(); t++
                    }
                    track.write(buf, 0, size)
                }
                if (run == mine) track.stop() else { track.pause(); track.flush() }
                if (run == mine) Thread.sleep(250)
            } finally { track.release() }
            if (run == mine) { playing = null; onChange(null) }
        }
    }
    fun stop() { run++; playing = null; onChange(null) }

    private companion object { const val RATE = 48_000 }
}
