package app.soundalive.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

class ConversionTest {
    private val sr = 48_000

    private fun sine(freq: Double, sec: Double, amp: Double = 0.5) =
        FloatArray((sec * sr).toInt()) { (amp * sin(2 * PI * freq * it / sr)).toFloat() }

    private fun mean(xs: List<Float>) = xs.sum() / xs.size

    @Test
    fun frameSizeIsTenMilliseconds() {
        val fx = FeatureExtractor(sr)
        assertEquals(480, fx.frameSize)
        assertEquals(100, fx.processAll(FloatArray(sr)).size)
    }

    @Test
    fun silenceGivesNoVibration() {
        val steps = HapticPipeline(sr, HapticMode.AMPLITUDE).processAll(FloatArray(sr))
        assertTrue(steps.all { it.frame.amplitude == 0f && !it.frame.hit })
        assertTrue(steps.all { it.command == null })
        assertTrue(steps.all { it.features.peak == 0f })
    }

    @Test
    fun lowToneIsBassHighToneIsNot() {
        val low = FeatureExtractor(sr).processAll(sine(60.0, 0.5)).drop(10)
        val high = FeatureExtractor(sr).processAll(sine(2000.0, 0.5)).drop(10)
        assertTrue("60Hz bass=${mean(low.map { it.bass })}", mean(low.map { it.bass }) > 0.7f)
        assertTrue("2kHz bass=${mean(high.map { it.bass })}", mean(high.map { it.bass }) < 0.1f)
        // 둘 다 크기는 비슷하게 크다
        assertTrue(mean(low.map { it.loudness }) > 0.7f)
        assertTrue(mean(high.map { it.loudness }) > 0.7f)
        // 고음은 밝고 저음은 어둡다
        assertTrue(mean(high.map { it.brightness }) > 0.6f)
        assertTrue(mean(low.map { it.brightness }) < 0.05f)
    }

    @Test
    fun impulseAfterSilenceIsTransientThatDecays() {
        val x = FloatArray(sr)
        // 0.5초 지점에 5ms 짜리 강한 충격
        val start = sr / 2
        for (i in 0 until sr * 5 / 1000) x[start + i] = if (i % 2 == 0) 0.9f else -0.9f
        val feats = FeatureExtractor(sr).processAll(x)
        val onset = start / 480
        assertTrue("onset transient=${feats[onset].transient}", feats[onset].transient > 0.8f)
        assertTrue(feats.take(onset).all { it.transient == 0f })
        // 충격이 끝난 뒤에는 금방 사라진다
        assertTrue(feats.drop(onset + 3).all { it.transient == 0f })
    }

    @Test
    fun steadyToneIsNotTransientAfterOnset() {
        val feats = FeatureExtractor(sr).processAll(sine(100.0, 1.0))
        assertTrue(feats.drop(30).all { it.transient < 0.05f })
    }

    @Test
    fun amplitudeNeverExceedsIntensityCap() {
        for (cap in listOf(0.2f, 0.5f, 1.0f)) {
            val p = HapticPipeline(sr, HapticMode.AMPLITUDE, HapticSettings(intensity = cap, bassWeight = 2f, transientWeight = 2f))
            p.gainDb = 24f // 일부러 과하게 키워도
            for (s in TestSound.entries) {
                val steps = p.processAll(s.synthesize(sr))
                val maxAmp = steps.maxOf { it.frame.amplitude }
                assertTrue("$s cap=$cap max=$maxAmp", maxAmp <= cap + 1e-6f)
                val capInt = (cap * 255).toInt() + 1
                steps.mapNotNull { it.command as? VibrationCommand.Waveform }.forEach { w ->
                    assertTrue(w.amplitudes.all { it in 0..capInt && it <= 255 })
                }
                p.reset()
            }
        }
    }

    @Test
    fun intensityZeroMeansNoCommands() {
        val p = HapticPipeline(sr, HapticMode.AMPLITUDE, HapticSettings(intensity = 0f))
        val steps = p.processAll(TestSound.MIX.synthesize(sr))
        assertTrue(steps.all { it.frame.amplitude == 0f })
        assertTrue(steps.all { it.command == null || it.command == VibrationCommand.Stop })
        assertFalse(steps.any { it.command is VibrationCommand.Waveform })
    }

    @Test
    fun settingsAreClamped() {
        val s = HapticSettings(intensity = 3f).sanitized()
        assertEquals(1f, s.intensity)
        assertEquals(255, VibrationPlanner.toAmp(5f))
        assertEquals(0, VibrationPlanner.toAmp(0.01f))
    }

    @Test
    fun punchesProduceHitsAndStopAfter() {
        // 끝에 0.5초 무음을 붙여 진동이 스스로 멈추는지 본다
        val steps = HapticPipeline(sr, HapticMode.AMPLITUDE).processAll(TestSound.PUNCH.synthesize(sr) + FloatArray(sr / 2))
        val hits = steps.count { it.frame.hit }
        assertEquals("타격 4번이 4번의 hit으로", 4, hits)
        assertTrue(steps.any { it.command is VibrationCommand.Waveform })
        // 마지막에는 멈춤 명령으로 끝난다(이후 명령 없음)
        val last = steps.last { it.command != null }.command
        assertEquals(VibrationCommand.Stop, last)
    }

    @Test
    fun onOffModeEmitsPulsesOnlyOnHits() {
        val steps = HapticPipeline(sr, HapticMode.ON_OFF).processAll(TestSound.GUNSHOT.synthesize(sr))
        val cmds = steps.mapNotNull { it.command }
        assertEquals(3, cmds.size)
        cmds.forEach {
            it as VibrationCommand.Pulse
            assertTrue(it.durationMs in 12L..50L)
        }
    }

    @Test
    fun engineIsContinuousButHasNoRepeatedHits() {
        // 음악 감상처럼 크기 그대로 반응하는 설정(효과음 위주 끔)
        val steps = HapticPipeline(sr, HapticMode.AMPLITUDE, HapticSettings(effectsOnly = false)).processAll(TestSound.ENGINE.synthesize(sr))
        val mid = steps.subList(40, 200)
        assertTrue(mean(mid.map { it.frame.amplitude }) > 0.3f)
        assertTrue(steps.count { it.frame.hit } <= 1)
    }

    @Test
    fun envelopeModeEndsHitsAtZero() {
        val steps = HapticPipeline(sr, HapticMode.ENVELOPE).processAll(TestSound.PUNCH.synthesize(sr))
        val envs = steps.mapNotNull { it.command as? VibrationCommand.Envelope }
        assertEquals(4, envs.size)
        envs.forEach { e ->
            assertEquals(0f, e.points.last().intensity)
            assertTrue(e.points.all { it.durationMs > 0 && it.intensity in 0f..1f && it.sharpness in 0f..1f })
        }
    }

    @Test
    fun waveformChunksAreShortAndHoldTheLastValue() {
        val p = HapticPipeline(sr, HapticMode.AMPLITUDE, HapticSettings(effectsOnly = false), chunkFrames = 3)
        val ws = p.processAll(TestSound.ENGINE.synthesize(sr)).mapNotNull { it.command as? VibrationCommand.Waveform }
        assertTrue(ws.isNotEmpty())
        ws.forEach { w ->
            assertEquals(w.timingsMs.size, w.amplitudes.size)
            // 구간 3개(높은 소리면 구간마다 5ms 두 토막) + 유지 구간 하나
            assertTrue(w.timingsMs.size <= 3 * 2 + 1)
            assertTrue(w.totalMs <= 3 * 10 + 30)
        }
    }

    @Test
    fun streamingInOddBlocksMatchesWholeBuffer() {
        val x = TestSound.MIX.synthesize(sr)
        val whole = HapticPipeline(sr, HapticMode.AMPLITUDE).processAll(x).map { it.frame }
        val p = HapticPipeline(sr, HapticMode.AMPLITUDE)
        val streamed = ArrayList<HapticFrame>()
        var off = 0
        val block = 777
        while (off < x.size) {
            val n = minOf(block, x.size - off)
            p.process(x, off, n) { streamed.add(it.frame) }
            off += n
        }
        assertEquals(whole, streamed)
    }

    @Test
    fun testSoundsAreDeterministicAndInRange() {
        for (s in TestSound.entries) {
            val a = s.synthesize(sr)
            val b = s.synthesize(sr)
            assertTrue(a.contentEquals(b))
            assertTrue(a.isNotEmpty())
            assertTrue(a.all { it in -1f..1f })
        }
    }
}
