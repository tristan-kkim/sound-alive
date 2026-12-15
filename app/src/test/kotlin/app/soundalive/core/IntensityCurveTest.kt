package app.soundalive.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 세기 곡선(0.4.0): 느껴지는 범위에 dB를 고르게 펼치고, 차이 강조·바닥값이 기대대로 움직이는지 */
class IntensityCurveTest {
    @Test
    fun perceptualSpreadsLevelsAboveFloor() {
        val c = IntensityCurve(floor = 0.25f, contrast = 1f)
        assertEquals(1f, c.map(0f), 1e-4f)
        assertEquals(0.75f, c.map(-10f), 1e-4f)
        assertEquals(0.5f, c.map(-20f), 1e-4f)
        assertEquals(0f, c.map(-31f), 1e-4f)
        // 0.3.0(dB 1:1)은 -20dB를 0.1로 내 모터가 거의 못 느끼는 세기였다
        assertEquals(0.1f, IntensityCurve(IntensityCurve.Kind.LINEAR_DB).map(-20f), 1e-3f)
    }

    @Test
    fun contrastExaggeratesDifferences() {
        val normal = IntensityCurve(contrast = 1f)
        val strong = IntensityCurve(contrast = 2f)
        val dNormal = normal.map(0f) - normal.map(-6f)
        val dStrong = strong.map(0f) - strong.map(-6f)
        assertEquals(dNormal * 2f, dStrong, 1e-4f)
        // 범위 밖은 끈다(강조할수록 작은 소리는 일찍 꺼진다)
        assertEquals(0f, strong.map(-16f), 1e-4f)
    }

    @Test
    fun loudMediumQuietHitsAreClearlyApartInBandsMode() {
        val sr = 48_000
        fun burst(db: Double, sec: Double = 0.15) = FloatArray((sec * sr).toInt()) { i ->
            val t = i.toDouble() / sr
            (Math.pow(10.0, db / 20) * 1.414 * minOf(1.0, t / 0.003) * minOf(1.0, (sec - t) / 0.01) * kotlin.math.sin(2 * Math.PI * 80 * t)).toFloat()
        }
        fun sil(s: Double) = FloatArray((s * sr).toInt())
        val x = listOf(sil(0.1), burst(-6.0), sil(0.3), burst(-16.0), sil(0.3), burst(-26.0), sil(0.3)).let { p ->
            FloatArray(p.sumOf { it.size }).also { o -> var k = 0; p.forEach { it.copyInto(o, k); k += it.size } }
        }
        fun thuds(c: IntensityCurve) = HapticPipeline(sr, HapticMode.BANDS, HapticSettings(intensity = 1f, effectsOnly = false, curve = c))
            .processAll(x).mapNotNull { it.command as? VibrationCommand.Primitive }.filter { it.kind == PrimitiveKind.THUD }.map { it.scale }
        val perceptual = thuds(IntensityCurve())
        val linear = thuds(IntensityCurve(IntensityCurve.Kind.LINEAR_DB))
        assertEquals(3, perceptual.size)
        // 체감 곡선: 세 타격이 모두 바닥값 위에서 고르게(대략 1.0 / 0.7 / 0.45)
        assertTrue("$perceptual", perceptual[2] >= 0.3f && perceptual[0] - perceptual[1] > 0.15f && perceptual[1] - perceptual[2] > 0.15f)
        // dB 1:1: 가장 작은 타격은 0.2 아래(모터 하위 구간)
        assertTrue("$linear", linear[2] < 0.2f)
    }
}
