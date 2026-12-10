package app.soundalive.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin
import kotlin.math.sqrt

/** 대역 분담 방식: 대역마다 다른 출력, 세기 차이 유지, primitive와 파형이 서로 끊지 않음 */
class BandPlannerTest {
    private val sr = 48_000

    private fun burst(freq: Double, rmsDb: Double, sec: Double = 0.15): FloatArray {
        val amp = Math.pow(10.0, rmsDb / 20) * sqrt(2.0)
        val n = (sec * sr).toInt()
        return FloatArray(n) { i ->
            val t = i.toDouble() / sr
            val env = minOf(1.0, t / 0.003) * minOf(1.0, (sec - t) / 0.01)
            (amp * env * sin(2 * PI * freq * t)).toFloat()
        }
    }

    private fun silence(sec: Double) = FloatArray((sec * sr).toInt())
    private fun concat(vararg p: FloatArray): FloatArray {
        val o = FloatArray(p.sumOf { it.size }); var k = 0
        for (x in p) { x.copyInto(o, k); k += x.size }
        return o
    }

    private fun run(x: FloatArray, s: HapticSettings = HapticSettings(effectsOnly = false, curve = IntensityCurve(IntensityCurve.Kind.LINEAR_DB))) =
        HapticPipeline(sr, HapticMode.BANDS, s).processAll(x)

    private fun prims(steps: List<HapticPipeline.Step>) = steps.mapNotNull { it.command as? VibrationCommand.Primitive }

    @Test
    fun eachBandGetsItsOwnPrimitive() {
        fun kinds(freq: Double) = prims(run(concat(silence(0.1), burst(freq, -12.0)))).map { it.kind }.toSet()
        assertEquals(setOf(PrimitiveKind.THUD), kinds(80.0))
        assertEquals(setOf(PrimitiveKind.CLICK), kinds(400.0))
        assertEquals(setOf(PrimitiveKind.TICK), kinds(6000.0))
    }

    @Test
    fun bassAlsoDrivesAWaveformButHighDoesNot() {
        val low = run(concat(silence(0.1), burst(80.0, -12.0, 0.4)))
        val high = run(concat(silence(0.1), burst(6000.0, -12.0, 0.4)))
        assertTrue(low.any { it.command is VibrationCommand.Waveform })
        assertFalse(high.any { it.command is VibrationCommand.Waveform })
    }

    @Test
    fun loudAndQuietHitsStayDifferent() {
        // 큰 타격 뒤에 10dB, 20dB 작은 타격: 진폭이 대략 1/3, 1/10로 줄어야 한다(기준이 천천히 내려오는 만큼 조금 덜).
        val x = concat(silence(0.1), burst(80.0, -6.0), silence(0.3), burst(80.0, -16.0), silence(0.3), burst(80.0, -26.0), silence(0.3))
        val p = prims(run(x)).filter { it.kind == PrimitiveKind.THUD }
        assertEquals(3, p.size)
        val r1 = p[1].scale / p[0].scale
        val r2 = p[2].scale / p[0].scale
        assertTrue("r1=$r1", r1 in 0.25f..0.45f)
        assertTrue("r2=$r2", r2 in 0.08f..0.18f)
        // 세기 파형도 같은 방향
        val steps = run(x)
        val seg = 45
        val peaks = (0..2).map { i -> steps.subList(10 + i * seg, 10 + (i + 1) * seg).maxOf { it.frame.amplitude } }
        assertTrue("$peaks", peaks[0] > peaks[1] * 2 && peaks[1] > peaks[2] * 2)
    }

    @Test
    fun primitivesAndWaveformsDoNotCutEachOther() {
        val durations = mapOf(PrimitiveKind.THUD to 60L, PrimitiveKind.CLICK to 20L, PrimitiveKind.TICK to 10L, PrimitiveKind.LOW_TICK to 20L)
        val steps = HapticPipeline(sr, HapticMode.BANDS, HapticSettings(effectsOnly = false), primitiveDurationsMs = durations)
            .processAll(TestSound.MIX.synthesize(sr))
        var busyUntil = -1L
        steps.forEach { st ->
            val c = st.command ?: return@forEach
            val t = st.index * 10
            if (c is VibrationCommand.Waveform || c is VibrationCommand.Primitive) {
                assertTrue("명령이 ${t}ms에 앞 primitive(끝 ${busyUntil}ms)를 끊음: $c", t >= busyUntil)
            }
            if (c is VibrationCommand.Primitive) busyUntil = t + durations.getValue(c.kind)
        }
        assertTrue(prims(steps).isNotEmpty())
    }

    @Test
    fun steadySoundIsNotResentEveryChunk() {
        // 0.8초 이어지는 같은 크기 저음: 파형을 매 40ms마다 다시 보내지 않는다
        val steps = run(concat(silence(0.1), burst(60.0, -10.0, 1.5)))
        val waves = steps.count { it.command is VibrationCommand.Waveform }
        assertTrue("waves=$waves", waves in 1..20)
    }

    @Test
    fun capHoldsAndZeroIntensityIsSilent() {
        for (s in TestSound.entries) {
            val steps = HapticPipeline(sr, HapticMode.BANDS, HapticSettings(intensity = 0.4f, effectsOnly = false)).apply { gainDb = 24f }
                .processStereoAll(s.synthesizeStereo(sr))
            steps.forEach { st ->
                assertTrue(st.frame.amplitude <= 0.4f + 1e-6f)
                when (val c = st.command) {
                    is VibrationCommand.Primitive -> assertTrue(c.scale <= 0.4f + 1e-6f)
                    is VibrationCommand.Waveform -> assertTrue(c.amplitudes.all { it <= 103 })
                    else -> {}
                }
            }
        }
        val zero = HapticPipeline(sr, HapticMode.BANDS, HapticSettings(intensity = 0f)).processAll(TestSound.MIX.synthesize(sr))
        assertTrue(zero.all { it.command == null || it.command == VibrationCommand.Stop })
    }

    @Test
    fun gameModeSkipsSteadyMusicButKeepsEffects() {
        val x = TestSound.MUSIC_AND_EFFECTS.synthesize(sr)
        val game = run(x, HapticSettings(effectsOnly = true))
        val music = run(x, HapticSettings(effectsOnly = false))
        // 1.0~1.9초 음악만 나오는 구간
        val gameMusic = game.subList(100, 190).count { it.command != null && it.command != VibrationCommand.Stop }
        val musicMusic = music.subList(100, 190).count { it.command != null && it.command != VibrationCommand.Stop }
        assertTrue("game=$gameMusic music=$musicMusic", gameMusic <= 1 && musicMusic >= 3)
        // 2초 타격은 게임 모드에서도 THUD
        assertTrue(prims(game.subList(198, 215)).any { it.kind == PrimitiveKind.THUD })
    }

    @Test
    fun musicModeTicksAlongSustainedHighs() {
        // 1초 이어지는 고음(심벌 같은 소리): 효과음 위주 끔이면 TICK이 90~220ms 간격으로 반복
        val x = concat(silence(0.1), burst(6000.0, -14.0, 1.2))
        val steps = run(x)
        val ticks = steps.filter { (it.command as? VibrationCommand.Primitive)?.kind == PrimitiveKind.TICK }.map { it.index * 10 }
        assertTrue("ticks=$ticks", ticks.size in 4..14)
        val gaps = ticks.zipWithNext { a, b -> b - a }
        assertTrue("gaps=$gaps", gaps.all { it in 80L..260L })
        // 효과음 위주면 처음 한 번만
        val game = run(x, HapticSettings(effectsOnly = true))
        assertTrue(prims(game).size <= 1)
    }
}
