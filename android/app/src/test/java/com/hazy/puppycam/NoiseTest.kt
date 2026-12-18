package com.hazy.puppycam

import com.hazy.puppycam.camera.LoudnessMeter
import com.hazy.puppycam.camera.NoiseTrigger
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

class NoiseTest {
    private fun tone(hz: Double, rms: Double, rate: Int) = ShortArray(rate) { (rms * 1.4142 * sin(2 * PI * hz * it / rate)).toInt().toShort() }
    private fun measure(hz: Double, rms: Double, rate: Int): Float { val l = mutableListOf<Float>(); LoudnessMeter { l += it }.feed(tone(hz, rms, rate), rate, rate); assertEquals(10, l.size); return l.last() }

    @Test fun calibratedAtOneKilohertz() { for (r in listOf(16000, 48000)) assertEquals(90f, measure(1000.0, 2500.0, r), .5f) }
    @Test fun rumbleCountsLess() { assertTrue(measure(40.0, 2500.0, 16000) < 82f) }
    @Test fun silenceIsTheFloor() { assertEquals(22f, LoudnessMeter.toDb(0.0), .1f) }

    @Test fun oneBarkFiresOnceThenCoolsDown() {
        val t = NoiseTrigger().apply { threshold = 70f; cooldownMs = 60_000 }
        assertNull(t.level(69f, 0)); assertEquals(85f, t.level(85f, 100)!!, 0f)
        assertNull(t.level(90f, 30_000)); assertNotNull(t.level(90f, 60_200))
    }
    @Test fun holdNeedsALastingNoiseButAllowsPauses() {
        val t = NoiseTrigger().apply { threshold = 70f; holdMs = 3000 }
        assertNull(t.level(80f, 0)); assertNull(t.level(80f, 5000))
        assertNull(t.level(80f, 6000)); assertNull(t.level(95f, 7000)); assertEquals(95f, t.level(80f, 8000)!!, 0f)
    }
}
