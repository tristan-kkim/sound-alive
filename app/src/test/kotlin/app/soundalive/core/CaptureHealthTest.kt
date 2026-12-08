package app.soundalive.core

import org.junit.Assert.assertEquals
import org.junit.Test

class CaptureHealthTest {
    @Test
    fun signalMeansReceiving() {
        val h = CaptureHealth(silenceMs = 2000)
        h.start(0)
        h.onFrame(100, 0.2f)
        assertEquals(CaptureStatus.RECEIVING, h.status(150, otherPlaybackActive = true))
    }

    @Test
    fun silenceWhileOtherAppPlaysIsLikelyBlocked() {
        val h = CaptureHealth(silenceMs = 2000)
        h.start(0)
        for (t in 0L..3000L step 10) h.onFrame(t, 0f)
        assertEquals(CaptureStatus.STARTING, h.status(1000, true))
        assertEquals(CaptureStatus.LIKELY_BLOCKED, h.status(3000, true))
    }

    @Test
    fun noFramesAtAllStillResolves() {
        // 재생하는 앱이 없으면 표본이 오지 않을 수 있다: 시간만 지나도 판단이 나와야 한다
        val h = CaptureHealth(silenceMs = 2000)
        h.start(0)
        assertEquals(CaptureStatus.QUIET, h.status(5000, false))
        assertEquals(CaptureStatus.LIKELY_BLOCKED, h.status(5000, true))
    }

    @Test
    fun shortGapsDoNotTriggerBlockedAndSignalRecovers() {
        val h = CaptureHealth(silenceMs = 2000)
        h.start(0)
        h.onFrame(3000, 0.1f)
        h.onFrame(3500, 0f)
        assertEquals(CaptureStatus.RECEIVING, h.status(3500, true))
        assertEquals(CaptureStatus.LIKELY_BLOCKED, h.status(6000, true))
        h.onFrame(6010, 0.05f)
        assertEquals(CaptureStatus.RECEIVING, h.status(6010, true))
    }
}
