package com.hazy.puppycam

import com.hazy.puppycam.camera.flashOf
import com.hazy.puppycam.camera.glowOf
import com.hazy.puppycam.camera.lightOfFlash
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LightTest {
    @Test fun lowSettingsGlowAndHighOnesUseTheFlash() {
        assertEquals(0, flashOf(0, 5)); assertEquals(0f, glowOf(0, 5))
        assertEquals(0, flashOf(1, 5)); assertTrue(glowOf(1, 5) in 0.01f..0.05f)
        assertEquals(0, flashOf(39, 5)); assertEquals(1f, glowOf(39, 5))
        assertEquals(1, flashOf(40, 5)); assertEquals(0f, glowOf(40, 5))
        assertEquals(5, flashOf(100, 5))
        // Every flash step is reachable, and the steps only go up.
        assertEquals((1..5).toList(), (40..100).map { flashOf(it, 5) }.distinct())
    }
    @Test fun noFlashMeansTheWholeRangeGlows() {
        assertEquals(0, flashOf(100, 0)); assertEquals(1f, glowOf(100, 0))
    }
    @Test fun oldFlashStepsMapBackToTheSameStep() {
        for (t in 1..5) assertEquals(t, flashOf(lightOfFlash(t, 5), 5))
        assertEquals(0, lightOfFlash(0, 5))
    }
}
