package app.soundalive.core

import org.junit.Assert.assertEquals
import org.junit.Test

class CaptureHealthTest {
    private fun run(h: CaptureHealth, ms: Int, peak: Float, other: Boolean): CaptureStatus {
        var s = CaptureStatus.STARTING
        repeat(ms / 10) { s = h.update(peak, other) }
        return s
    }

    @Test
    fun signalMeansReceiving() {
        assertEquals(CaptureStatus.RECEIVING, run(CaptureHealth(), 100, 0.2f, true))
    }

    @Test
    fun silenceWhileOtherAppPlaysIsLikelyBlocked() {
        val h = CaptureHealth(silenceMs = 2000)
        assertEquals(CaptureStatus.STARTING, run(h, 1000, 0f, true))
        assertEquals(CaptureStatus.LIKELY_BLOCKED, run(h, 1500, 0f, true))
    }

    @Test
    fun silenceWithNoPlaybackIsQuiet() {
        assertEquals(CaptureStatus.QUIET, run(CaptureHealth(silenceMs = 2000), 3000, 0f, false))
    }

    @Test
    fun shortGapsDoNotTriggerBlocked() {
        val h = CaptureHealth(silenceMs = 2000)
        run(h, 3000, 0.1f, true)
        assertEquals(CaptureStatus.RECEIVING, run(h, 500, 0f, true))
        // 신호가 다시 들어오면 즉시 복구
        run(h, 3000, 0f, true)
        assertEquals(CaptureStatus.RECEIVING, h.update(0.05f, true))
    }
}
