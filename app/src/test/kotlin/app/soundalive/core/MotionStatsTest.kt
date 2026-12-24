package app.soundalive.core

import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.math.sin

/** 가속도계 측정값 계산(0.4.2) */
class MotionStatsTest {
    private fun shake(amp: Float, n: Int = 400, gravity: Float = 9.8f) = FloatArray(n * 3) { i ->
        val k = i / 3
        when (i % 3) {
            2 -> gravity + amp * sin(k * 2.1f)
            else -> 0.01f * sin(k * 0.7f)
        }
    }

    @Test
    fun rmsIgnoresGravityAndScalesWithShake() {
        val small = MotionStats.rms(shake(0.1f))
        val big = MotionStats.rms(shake(0.3f))
        assertEquals(3f, big / small, 0.1f)
        assertEquals(0.0f, MotionStats.rms(shake(0f)), 0.02f)
    }

    @Test
    fun verdictSeparatesFlatFromProportional() {
        assertEquals(MotionStats.Verdict.NO_SIGNAL, MotionStats.verdict(0.01f, 0.015f, 0.01f, 3.3f))
        assertEquals(MotionStats.Verdict.FLAT, MotionStats.verdict(0.9f, 1.0f, 0.01f, 3.3f))
        assertEquals(MotionStats.Verdict.WEAK, MotionStats.verdict(0.7f, 1.0f, 0.01f, 3.3f))
        assertEquals(MotionStats.Verdict.OK, MotionStats.verdict(0.3f, 1.0f, 0.01f, 3.3f))
        assertEquals(0.4f, MotionStats.aboveBaseline(0.5f, 0.3f), 1e-4f)
    }
}
