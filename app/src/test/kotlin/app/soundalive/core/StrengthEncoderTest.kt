package app.soundalive.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/** 세기 표현(0.4.2): 진폭 대신 길이·펄스 수·종류로 약·중·강이 갈리는지, 상한을 넘지 않는지 */
class StrengthEncoderTest {
    private val levels = listOf(0.3f, 0.6f, 1f)

    private fun enc(axis: StrengthAxis, cap: Float = 1f) = StrengthEncoder(axis).also { it.cap = cap }

    @Test
    fun amplitudeAxisLeavesCommandsUntouched() {
        val e = enc(StrengthAxis.AMPLITUDE)
        val w = VibrationCommand.Waveform(longArrayOf(10, 10), intArrayOf(50, 60))
        val p = VibrationCommand.Primitive(PrimitiveKind.THUD, 0.4f, 0)
        assertSame(w, e.encode(w, 0))
        assertSame(p, e.encode(p, 0))
    }

    @Test
    fun lengthAxisMakesStrongHitsAtLeastTwiceAsLong() {
        val e = enc(StrengthAxis.LENGTH)
        val ms = levels.map { (e.hit(PrimitiveKind.THUD, it) as VibrationCommand.Waveform).totalMs }
        assertTrue("$ms", ms[1] >= ms[0] * 2 && ms[2] >= ms[1] * 2)
        assertEquals(120L, ms[2])
        // 진폭은 세기 상한 그대로(255 이하), 상한을 낮추면 최대 길이도 줄어든다
        val half = enc(StrengthAxis.LENGTH, cap = 0.5f)
        val w = half.hit(PrimitiveKind.THUD, 1f) as VibrationCommand.Waveform
        assertEquals(60L, w.totalMs)
        assertEquals(128, w.amplitudes.max())
    }

    @Test
    fun densityAndKindAxesMapLevelsToCountAndPrimitive() {
        val d = enc(StrengthAxis.DENSITY)
        assertEquals(listOf(1, 2, 3), levels.map { (d.hit(PrimitiveKind.THUD, it) as VibrationCommand.Composition).parts.size })
        val k = enc(StrengthAxis.KIND)
        assertEquals(
            listOf(PrimitiveKind.TICK, PrimitiveKind.CLICK, PrimitiveKind.THUD),
            levels.map { (k.hit(PrimitiveKind.THUD, it) as VibrationCommand.Composition).parts.single().kind },
        )
        val m = enc(StrengthAxis.MIXED, cap = 0.8f)
        val parts = levels.map { (m.hit(PrimitiveKind.THUD, it) as VibrationCommand.Composition).parts }
        assertEquals(listOf(1, 1, 2), parts.map { it.size })
        assertTrue(parts.flatten().all { it.scale <= 0.8f + 1e-6f })
        assertTrue(parts[0][0].scale < parts[2][0].scale)
    }

    /**
     * 이어지는 진동: BandPlanner처럼 40ms마다 (40ms + 유지 30ms) 명령을 보내고, 새 명령이 이전 것을 대체한다고 펼친다.
     * 펄스 위상이 명령 경계에서 끊기지 않아야 켜짐 비율·펄스 수가 세기에 따라 달라진다.
     */
    private fun played(axis: StrengthAxis, level: Float, cap: Float = 1f, totalMs: Int = 1200): IntArray {
        val e = enc(axis, cap)
        val amp = (level * cap * 255).toInt()
        val out = IntArray(totalMs)
        var t = 0
        while (t < totalMs) {
            // null = 이 구간 전체가 꺼진 위상이라 보내지 않음(이전 명령의 꼬리도 꺼진 부분이다)
            val c = e.encode(VibrationCommand.Waveform(longArrayOf(10, 10, 10, 10, 30), IntArray(5) { amp }), t.toLong()) as VibrationCommand.Waveform?
            if (c == null) { t += 40; continue }
            var x = t
            for (i in c.timingsMs.indices) for (k in 0 until c.timingsMs[i]) { if (x < totalMs) out[x] = c.amplitudes[i]; x++ }
            t += 40
        }
        return out
    }

    private fun onFraction(a: IntArray) = a.count { it > 0 } / a.size.toFloat()
    private fun rises(a: IntArray) = (1 until a.size).count { a[it] > 0 && a[it - 1] == 0 }

    @Test
    fun continuousPulsesKeepPhaseAcrossCommands() {
        val len = levels.map { onFraction(played(StrengthAxis.LENGTH, it)) }
        assertTrue("길이(켜짐 비율) $len", len[0] < len[1] && len[1] < len[2])
        assertEquals(0.3f, len[0], 0.05f)
        val dens = levels.map { rises(played(StrengthAxis.DENSITY, it)) }
        assertTrue("펄스 수 $dens", dens[0] < dens[1] && dens[1] < dens[2])
        // 약: 1200ms에 150ms·(30/150)^0.3 ≈ 92ms 주기 → 약 13번, 강: 30ms 주기 → 약 40번
        assertEquals(13f, dens[0].toFloat(), 2f)
        assertEquals(40f, dens[2].toFloat(), 2f)
        // 켜진 부분의 진폭은 세기 상한을 넘지 않는다
        assertTrue(played(StrengthAxis.DENSITY, 1f, cap = 0.6f).all { it <= 153 })
    }

    @Test
    fun longHitIsNotCutByFollowingWaveform() {
        val e = enc(StrengthAxis.LENGTH).also { it.hitGapMs = 30 }
        val hit = e.encode(VibrationCommand.Primitive(PrimitiveKind.THUD, 1f, 0), 0) as VibrationCommand.Waveform
        assertEquals(120L, hit.totalMs)
        val w = VibrationCommand.Waveform(longArrayOf(10), intArrayOf(200))
        assertNull(e.encode(w, 100))
        assertNull(e.encode(w, 140))
        assertTrue(e.encode(w, 150) != null)
    }

    // ---- 파이프라인 전체: 소리 크기가 다른 저음 타격이 길이 차이로 나오는지 ----
    private val sr = 48_000

    private fun burst(rmsDb: Double, sec: Double = 0.15, freq: Double = 60.0): FloatArray {
        val amp = 10.0.pow(rmsDb / 20) * sqrt(2.0)
        val n = (sec * sr).toInt()
        return FloatArray(n) { i ->
            val t = i.toDouble() / sr
            val env = minOf(1.0, t / 0.003) * minOf(1.0, (sec - t) / 0.01)
            (amp * env * sin(2 * PI * freq * t)).toFloat()
        }
    }

    @Test
    fun pipelineTurnsLoudnessIntoHitLength() {
        val gap = FloatArray(sr * 6 / 10)
        val parts = listOf(gap, burst(-6.0), gap, burst(-16.0), gap, burst(-26.0), gap)
        val input = FloatArray(parts.sumOf { it.size }).also { o -> var k = 0; parts.forEach { p -> p.copyInto(o, k); k += p.size } }
        val p = HapticPipeline(sr, HapticMode.BANDS, HapticSettings(intensity = 1f, effectsOnly = false, rumble = 0f, strengthAxis = StrengthAxis.LENGTH))
        val hits = p.processAll(input).mapNotNull { it.command as? VibrationCommand.Waveform }
            .filter { it.timingsMs.size == 1 }.map { it.totalMs }
        assertTrue("타격 길이 $hits", hits.size >= 3)
        val (a, b, c) = hits.take(3)
        assertTrue("타격 길이 $hits", a > b && b > c)
        assertTrue(p.processAll(input).all { s -> (s.command as? VibrationCommand.Waveform)?.amplitudes?.all { it <= 255 } ?: true })
    }

    /** 0.4.2 검토에서 찾은 것: 대역 분담이 타격 뒤 보내는 멈춤이 여러 번 치기를 끊으면 안 된다 */
    @Test
    fun repeatedHitsAreNotCancelledByFollowingStop() {
        val gap = FloatArray(sr * 6 / 10)
        // 중·고음 타격(CLICK): 저음 꼬리가 없어 대역 분담이 약 90ms 뒤 멈춤을 보낸다. CLICK 3번은 약 165ms
        val click = burst(-6.0, 0.02, freq = 3000.0)
        val input = FloatArray(gap.size * 2 + click.size).also { click.copyInto(it, gap.size) }
        val p = HapticPipeline(sr, HapticMode.BANDS, HapticSettings(intensity = 1f, effectsOnly = false, rumble = 0f, strengthAxis = StrengthAxis.DENSITY))
        val steps = p.processAll(input)
        val hitIdx = steps.indexOfFirst { it.command is VibrationCommand.Composition }
        assertTrue("타격이 없음", hitIdx >= 0)
        val comp = steps[hitIdx].command as VibrationCommand.Composition
        assertTrue("큰 타격은 2번 이상: ${comp.parts.size}", comp.parts.size >= 2)
        val endMs = comp.parts.sumOf { it.delayMs + it.kind.defaultDurationMs }
        val cutters = steps.drop(hitIdx + 1).filter { (it.index - steps[hitIdx].index) * 10 < endMs && it.command != null }
        assertTrue("타격 ${comp.parts.size}번 도중 다른 명령: ${cutters.map { it.index to it.command }}", cutters.isEmpty())
        // 대역 분담이 보낸 멈춤은 타격이 끝난 뒤에는 그대로 나간다(타격이 길지 않을 때)
        val plain = HapticPipeline(sr, HapticMode.BANDS, HapticSettings(intensity = 1f, effectsOnly = false, rumble = 0f))
        assertTrue(plain.processAll(input).any { it.command == VibrationCommand.Stop })
    }
}
