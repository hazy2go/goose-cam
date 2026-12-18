package com.hazy.puppycam.camera

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Process
import android.util.Log
import kotlin.concurrent.thread

/**
 * Listens while nobody is watching. 16 kHz and half-second reads keep the processor asleep most of the time;
 * [quick] switches to short reads when someone looks at the live meter or a clip is being recorded.
 */
class Mic(private val onPcm: (ShortArray, Int, Int) -> Unit) {
    @Volatile private var run = 0
    @Volatile var quick = false
    private var on = false

    @SuppressLint("MissingPermission")
    @Synchronized fun start() {
        if (on) return
        on = true
        val mine = ++run
        thread(name = "mic") {
            Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
            val buf = ShortArray(RATE / 2)
            while (run == mine) {
                val rec = runCatching {
                    AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, RATE * 2 * 2)
                }.getOrNull()
                try {
                    if (rec?.state == AudioRecord.STATE_INITIALIZED) {
                        rec.startRecording()
                        while (run == mine) {
                            val n = rec.read(buf, 0, if (quick) RATE / 10 else buf.size)
                            if (n <= 0) break
                            if (run == mine) onPcm(buf, n, RATE)
                        }
                        rec.stop()
                    }
                } catch (e: Exception) { Log.w("PuppyCam", "mic", e) } finally { rec?.release() }
                if (run == mine) Thread.sleep(1000)
            }
        }
    }
    @Synchronized fun stop() { on = false; run++ }

    private companion object { const val RATE = 16_000 }
}
