package com.hazy.puppycam.camera

import kotlin.math.log10
import kotlin.math.sqrt

/**
 * Turns microphone samples into an estimated loudness in dB, ten times a second.
 * Android requires the VOICE_RECOGNITION source to read about 2500 RMS at 90 dB SPL, which is where the offset comes from.
 */
class LoudnessMeter(private val onLevel: (Float) -> Unit) {
    private var sum = 0.0
    private var n = 0
    private var lowIn = 0.0
    private var low = 0.0

    fun feed(pcm: ShortArray, len: Int, rate: Int) {
        val window = rate / 10
        // One-pole high pass around 120 Hz, so fridge hum and passing trucks count less than a bark.
        val a = 1.0 / (1.0 + 2 * Math.PI * 120 / rate)
        for (i in 0 until len) {
            val x = pcm[i].toDouble()
            low = a * (low + x - lowIn); lowIn = x
            sum += low * low
            if (++n >= window) {
                onLevel(toDb(sqrt(sum / n)))
                sum = 0.0; n = 0
            }
        }
    }

    companion object {
        fun toDb(rms: Double) = (20 * log10(maxOf(rms, 1.0) / 2500.0) + 90).toFloat().coerceIn(20f, 112f)
    }
}

/** Decides when noise is worth telling someone about. Time is passed in so it can be tested. */
class NoiseTrigger {
    var threshold = 72f
    var holdMs = 0L
    var cooldownMs = 60_000L
    private var firstLoud = 0L
    private var lastLoud = 0L
    private var lastFired = Long.MIN_VALUE / 2
    private var peak = 0f

    /** Last moment it was loud; keeps a recording going while the noise lasts. */
    val loudAt get() = lastLoud

    /** Returns the peak level when an alert should go out, otherwise null. */
    fun level(db: Float, now: Long): Float? {
        if (db < threshold) return null
        // Barking comes in bursts: a pause of up to 1.2 s still counts as the same noise.
        if (now - lastLoud > 1200) { firstLoud = now; peak = 0f }
        lastLoud = now
        peak = maxOf(peak, db)
        if (now - firstLoud < holdMs || now - lastFired < cooldownMs) return null
        lastFired = now
        return peak
    }
}
