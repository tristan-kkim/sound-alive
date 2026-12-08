package app.soundalive.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random

/** 음높이, 좌우(서라운드), 배경음악 억제 */
class DetailTest {
    private val sr = 48_000

    private fun sine(freq: Double, sec: Double, amp: Double = 0.5) =
        FloatArray((sec * sr).toInt()) { (amp * sin(2 * PI * freq * it / sr)).toFloat() }

    private fun stereo(l: FloatArray, r: FloatArray) = FloatArray(l.size * 2) { if (it % 2 == 0) l[it / 2] else r[it / 2] }

    private fun mean(xs: List<Float>) = xs.sum() / xs.size

    private fun pitchOf(freq: Double) = mean(FeatureExtractor(sr).processAll(sine(freq, 0.5)).drop(10).map { it.pitch })

    @Test
    fun pitchRisesWithFrequency() {
        val ps = listOf(60.0, 300.0, 1000.0, 4000.0).map { pitchOf(it) }
        for (i in 1 until ps.size) assertTrue("pitch=$ps", ps[i] > ps[i - 1] + 0.1f)
        assertTrue(ps.first() < 0.15f)
        assertTrue(ps.last() > 0.85f)
    }

    @Test
    fun pitchStepsGetSharperAndChangeTexture() {
        val steps = HapticPipeline(sr, HapticMode.AMPLITUDE).processAll(TestSound.PITCH_STEPS.synthesize(sr))
        val hits = steps.filter { it.frame.hit }
        assertEquals("음 다섯 개가 타격 다섯 번으로", 5, hits.size)
        val sharp = hits.map { it.frame.sharpness }
        for (i in 1 until sharp.size) assertTrue("sharpness=$sharp", sharp[i] >= sharp[i - 1])
        assertEquals(VibrationPlanner.Texture.SMOOTH, VibrationPlanner.textureOf(hits.first().frame.pitch))
        assertEquals(VibrationPlanner.Texture.BUZZ, VibrationPlanner.textureOf(hits.last().frame.pitch))
    }

    @Test
    fun highPitchWaveformIsFinerThanLowPitch() {
        fun firstWave(freq: Double): VibrationCommand.Waveform {
            val x = FloatArray(sr / 10) + sine(freq, 0.3, 0.7)
            // 음높이를 따라잡은 뒤(세 번째 묶음)를 본다
            return HapticPipeline(sr, HapticMode.AMPLITUDE, HapticSettings(effectsOnly = false)).processAll(x)
                .mapNotNull { it.command as? VibrationCommand.Waveform }.filter { it.timingsMs.size > 2 }[2]
        }
        val low = firstWave(60.0)
        val high = firstWave(4000.0)
        assertTrue("low=$low", low.timingsMs.dropLast(1).all { it == 10L })
        assertTrue("high=$high", high.timingsMs.dropLast(1).all { it == 5L })
        // 높은 소리는 5ms마다 세게/약하게 번갈아
        assertTrue(high.amplitudes[0] > high.amplitudes[1])
    }

    @Test
    fun pitchTextureOffKeepsItSmooth() {
        val x = FloatArray(sr / 10) + sine(4000.0, 0.3, 0.7)
        val ws = HapticPipeline(sr, HapticMode.AMPLITUDE, HapticSettings(pitchTexture = false)).processAll(x)
            .mapNotNull { it.command as? VibrationCommand.Waveform }
        assertTrue(ws.isNotEmpty())
        assertTrue(ws.all { w -> w.timingsMs.dropLast(1).all { it == 10L } })
    }

    @Test
    fun panFollowsChannelAndWidthNeedsBothSides() {
        val tone = sine(200.0, 0.4)
        val zero = FloatArray(tone.size)
        val left = FeatureExtractor(sr).processStereoAll(stereo(tone, zero)).drop(5)
        val right = FeatureExtractor(sr).processStereoAll(stereo(zero, tone)).drop(5)
        val center = FeatureExtractor(sr).processStereoAll(stereo(tone, tone)).drop(5)
        assertTrue(mean(left.map { it.pan }) < -0.9f)
        assertTrue(mean(right.map { it.pan }) > 0.9f)
        assertTrue(kotlin.math.abs(mean(center.map { it.pan })) < 0.05f)
        // 한쪽에서만 나는 소리와 가운데 소리는 퍼짐이 없다
        assertTrue(mean(left.map { it.width }) < 0.05f)
        assertTrue(mean(center.map { it.width }) < 0.05f)
        // 좌우가 서로 다른 잡음(주변음)은 넓다
        val rl = Random(1); val rr = Random(2)
        val nl = FloatArray(sr / 2) { (rl.nextFloat() * 2 - 1) * 0.3f }
        val nr = FloatArray(sr / 2) { (rr.nextFloat() * 2 - 1) * 0.3f }
        val wide = FeatureExtractor(sr).processStereoAll(stereo(nl, nr)).drop(5)
        assertTrue("width=${mean(wide.map { it.width })}", mean(wide.map { it.width }) > 0.7f)
    }

    @Test
    fun leftAndRightHitsHaveMirroredPatterns() {
        val steps = HapticPipeline(sr, HapticMode.AMPLITUDE).processStereoAll(TestSound.LEFT_RIGHT.synthesizeStereo(sr))
        val side = steps.mapNotNull { st -> (st.command as? VibrationCommand.Waveform)?.takeIf { it.timingsMs.size == 3 && it.amplitudes[1] == 0 } }
        val lefts = side.filter { it.pan < 0 }
        val rights = side.filter { it.pan > 0 }
        assertTrue("left=${lefts.size} right=${rights.size}", lefts.size >= 3 && rights.size >= 3)
        // 왼쪽: 강-약, 오른쪽: 약-강
        lefts.forEach { assertTrue("$it", it.amplitudes[0] > it.amplitudes[2]) }
        rights.forEach { assertTrue("$it", it.amplitudes[0] < it.amplitudes[2]) }
    }

    @Test
    fun envelopeModeSideHitsAreTwoTaps() {
        val steps = HapticPipeline(sr, HapticMode.ENVELOPE).processStereoAll(TestSound.LEFT_RIGHT.synthesizeStereo(sr))
        val envs = steps.mapNotNull { it.command as? VibrationCommand.Envelope }.filter { it.points.size == 4 }
        assertTrue(envs.size >= 6)
        envs.forEach { e ->
            assertEquals(0f, e.points.last().intensity)
            assertEquals(0f, e.points[1].intensity)
        }
    }

    @Test
    fun spatialOffGivesCenterPatterns() {
        val steps = HapticPipeline(sr, HapticMode.AMPLITUDE, HapticSettings(spatial = false))
            .processStereoAll(TestSound.LEFT_RIGHT.synthesizeStereo(sr))
        assertTrue(steps.all { it.frame.pan == 0f })
        assertTrue(steps.none { st -> (st.command as? VibrationCommand.Waveform)?.let { it.timingsMs.size == 3 && it.amplitudes[1] == 0 } == true })
    }

    @Test
    fun onOffModeSideHitsAreTwoPulses() {
        val steps = HapticPipeline(sr, HapticMode.ON_OFF).processStereoAll(TestSound.LEFT_RIGHT.synthesizeStereo(sr))
        val ws = steps.mapNotNull { it.command as? VibrationCommand.Waveform }
        assertTrue(ws.size >= 6)
        ws.forEach { assertEquals(0, it.amplitudes[1]) }
    }

    @Test
    fun backgroundMusicIsSuppressedButEffectsPass() {
        val x = TestSound.MUSIC_AND_EFFECTS.synthesize(sr)
        val on = HapticPipeline(sr, HapticMode.AMPLITUDE).processAll(x)
        val off = HapticPipeline(sr, HapticMode.AMPLITUDE, HapticSettings(effectsOnly = false)).processAll(x)
        // 1.0~1.9초: 음악만 나오는 구간
        val musicOn = mean(on.subList(100, 190).map { it.frame.amplitude })
        val musicOff = mean(off.subList(100, 190).map { it.frame.amplitude })
        assertTrue("music on=$musicOn off=$musicOff", musicOn < 0.08f && musicOff > 0.3f)
        // 2.0초 타격, 3.5초 폭발은 효과음 위주에서도 남는다
        val punch = on.subList(199, 215).maxOf { it.frame.amplitude }
        val boom = on.subList(349, 380).maxOf { it.frame.amplitude }
        assertTrue("punch=$punch boom=$boom", punch > 0.35f && boom > 0.35f)
    }

    @Test
    fun higherEffectsThresholdReactsLess() {
        val x = TestSound.MUSIC_AND_EFFECTS.synthesize(sr)
        fun total(th: Float) = HapticPipeline(sr, HapticMode.AMPLITUDE).apply { effectsThresholdDb = th }
            .processAll(x).sumOf { it.frame.amplitude.toDouble() }
        assertTrue(total(3f) > total(12f))
    }

    @Test
    fun frequencyModeChunksCarryPitchAndStayUnderCap() {
        val p = HapticPipeline(sr, HapticMode.FREQUENCY, HapticSettings(intensity = 0.5f, effectsOnly = false))
        val fs = p.processAll(TestSound.PITCH_STEPS.synthesize(sr)).mapNotNull { it.command as? VibrationCommand.Frequency }
        assertTrue(fs.isNotEmpty())
        fs.forEach { f -> f.points.forEach { assertTrue(it.amplitude <= 0.5f + 1e-6f && it.pitch in 0f..1f && it.durationMs > 0) } }
        val pitches = fs.flatMap { it.points.map { p -> p.pitch } }
        assertTrue(pitches.max() - pitches.min() > 0.5f)
    }

    @Test
    fun capHoldsForAllNewSoundsAndModes() {
        for (mode in HapticMode.entries) for (s in TestSound.entries) {
            val p = HapticPipeline(sr, mode, HapticSettings(intensity = 0.4f, bassWeight = 2f, transientWeight = 2f)).apply { gainDb = 24f }
            p.processStereoAll(s.synthesizeStereo(sr)).forEach { st ->
                assertTrue(st.frame.amplitude <= 0.4f + 1e-6f)
                when (val c = st.command) {
                    is VibrationCommand.Waveform -> assertTrue("$mode $s $c", c.amplitudes.all { it in 0..103 })
                    is VibrationCommand.Envelope -> assertTrue(c.points.all { it.intensity <= 0.4f + 1e-6f })
                    is VibrationCommand.Frequency -> assertTrue(c.points.all { it.amplitude <= 0.4f + 1e-6f })
                    else -> {}
                }
            }
        }
    }

    @Test
    fun stereoStreamingInOddBlocksMatchesWhole() {
        val x = TestSound.LEFT_RIGHT.synthesizeStereo(sr)
        val whole = HapticPipeline(sr, HapticMode.AMPLITUDE).processStereoAll(x).map { it.frame }
        val p = HapticPipeline(sr, HapticMode.AMPLITUDE)
        val streamed = ArrayList<HapticFrame>()
        val total = x.size / 2
        var off = 0
        while (off < total) {
            val n = minOf(331, total - off)
            p.processStereo(x, off, n) { streamed.add(it.frame) }
            off += n
        }
        assertEquals(whole, streamed)
    }
}
