package app.soundalive.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.PI
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * 소리 크기 그대로(0.4.3): 실제 캡처와 같은 경로(스테레오 PCM → [HapticPipeline.processStereo] → 최종 명령)에
 * 단계별 음량·크레셴도·감쇠·같은 소리 다른 게인·무음·스테레오를 넣고, 최종 명령을 1ms 단위 "모터에 걸린 세기"로 펼쳐 잰다.
 * 같은 입력을 0.4.2 기본(대역 분담 + 효과음 위주)에도 넣어 차이를 남긴다. 결과: app/build/reports/haptics/direct.md
 */
class DirectLoudnessTest {
    private val sr = 48_000
    private val report = StringBuilder()
    private fun line(s: String = "") { report.appendLine(s) }

    /** 게임 효과음 같은 소리: 70Hz + 300Hz + 잡음, 크기는 RMS dBFS. 같은 seed면 같은 소리 */
    private fun sound(sec: Double, rmsDb: (Double) -> Double, seed: Int = 7): FloatArray {
        val n = (sec * sr).toInt()
        val rnd = Random(seed)
        val out = FloatArray(n)
        for (i in 0 until n) {
            val t = i.toDouble() / sr
            val raw = 0.6 * sin(2 * PI * 70 * t) + 0.4 * sin(2 * PI * 300 * t) + 0.35 * (rnd.nextDouble() * 2 - 1)
            out[i] = (raw * 10.0.pow(rmsDb(t) / 20) / RAW_RMS).toFloat()
        }
        return out
    }

    private fun silence(sec: Double) = FloatArray((sec * sr).toInt())

    private fun concat(vararg parts: FloatArray): FloatArray {
        val o = FloatArray(parts.sumOf { it.size }); var k = 0
        for (p in parts) { p.copyInto(o, k); k += p.size }
        return o
    }

    /** 모노 → 스테레오 인터리브. [left], [right]: 채널별 배율 */
    private fun stereo(m: FloatArray, left: Float = 1f, right: Float = 1f) = FloatArray(m.size * 2) { i -> m[i / 2] * if (i % 2 == 0) left else right }

    private val directSettings = HapticSettings(intensity = 1f)
    private val bandsSettings = HapticSettings(intensity = 1f) // 0.4.2 기본: 대역 분담, 효과음 위주, 체감 곡선

    private fun run(mode: HapticMode, st: FloatArray, settings: HapticSettings, amplitudeControl: Boolean = true) =
        HapticPipeline(sr, mode, settings, chunkFrames = 3, amplitudeControl = amplitudeControl).processStereoAll(st)

    /** 명령 흐름을 1ms 단위 세기(0..1)로. 새 명령은 이전 것을 대체하고, 멈춤은 0으로 */
    private fun motor(steps: List<HapticPipeline.Step>): FloatArray {
        val total = steps.size * 10 + 200
        val a = FloatArray(total)
        for (st in steps) {
            val start = (st.index * 10).toInt()
            val values: List<Pair<Long, Float>> = when (val c = st.command) {
                null -> continue
                is VibrationCommand.Waveform -> c.timingsMs.indices.map { c.timingsMs[it] to c.amplitudes[it] / 255f }
                is VibrationCommand.Primitive -> listOf(c.kind.defaultDurationMs to c.scale)
                is VibrationCommand.Composition -> c.parts.flatMap { listOf(it.delayMs.toLong() to 0f, it.kind.defaultDurationMs to it.scale) }
                is VibrationCommand.Pulse -> listOf(c.durationMs to 1f)
                is VibrationCommand.Envelope -> c.points.map { it.durationMs to it.intensity }
                is VibrationCommand.Frequency -> c.points.map { it.durationMs to it.amplitude }
                VibrationCommand.Stop -> emptyList()
            }
            var t = start
            for ((ms, v) in values) { for (k in 0 until ms.toInt()) if (t + k < total) a[t + k] = v; t += ms.toInt() }
            for (k in t until total) a[k] = 0f
        }
        return a
    }

    private fun mean(a: FloatArray, fromMs: Int, toMs: Int) = (fromMs until toMs).map { a[it] }.average().toFloat()

    @Test
    fun stepsSameSoundDifferentLevels() {
        val levels = listOf(-6.0, -16.0, -26.0, -36.0)
        val input = concat(*levels.flatMap { db -> listOf(sound(0.8, { db }), silence(0.4)) }.toTypedArray())
        val d = motor(run(HapticMode.DIRECT, stereo(input), directSettings))
        val b = motor(run(HapticMode.BANDS, stereo(input), bandsSettings))
        // 각 단계의 200~700ms 평균(시작 직후 타격 제외)
        val dm = levels.indices.map { mean(d, it * 1200 + 200, it * 1200 + 700) }
        val bm = levels.indices.map { mean(b, it * 1200 + 200, it * 1200 + 700) }
        line("## 1. 같은 소리 -6/-16/-26/-36 dBFS (각 0.8초, 사이 무음 0.4초), 세기 상한 100%")
        line("| 크기 | 소리 크기 그대로 | 0.4.2 기본(대역 분담) |")
        line("|---|---|---|")
        levels.indices.forEach { line("| ${levels[it].toInt()} dBFS | %.2f | %.2f |".format(dm[it], bm[it])) }
        line()
        // 10dB마다 범위 42dB 기준 약 0.24씩 약해진다
        for (i in 1 until dm.size) assertEquals("단계 $i: $dm", 10f / 42f, dm[i - 1] - dm[i], 0.04f)
        assertEquals(1f, dm[0], 0.03f)
        // 무음 구간(각 단계 뒤 100~400ms)은 0
        levels.indices.forEach { assertEquals(0f, mean(d, it * 1200 + 900, it * 1200 + 1200), 1e-6f) }
    }

    @Test
    fun crescendoAndDecayFollowLoudness() {
        val up = sound(3.0, { t -> -42.0 + 36.0 * t / 3.0 })
        val down = sound(3.0, { t -> -6.0 - 36.0 * t / 3.0 }, seed = 9)
        val d = motor(run(HapticMode.DIRECT, stereo(concat(up, down)), directSettings))
        val b = motor(run(HapticMode.BANDS, stereo(concat(up, down)), bandsSettings))
        val upSeg = (0 until 6).map { mean(d, it * 500, it * 500 + 500) }
        val downSeg = (0 until 6).map { mean(d, 3000 + it * 500, 3000 + it * 500 + 500) }
        val bUp = (0 until 6).map { mean(b, it * 500, it * 500 + 500) }
        val bDown = (0 until 6).map { mean(b, 3000 + it * 500, 3000 + it * 500 + 500) }
        line("## 2. 크레셴도 -42→-6 dBFS(3초), 감쇠 -6→-42 dBFS(3초), 0.5초 평균")
        line("- 소리 크기 그대로 커질 때: ${upSeg.joinToString(" → ") { "%.2f".format(it) }}")
        line("- 소리 크기 그대로 작아질 때: ${downSeg.joinToString(" → ") { "%.2f".format(it) }}")
        line("- 0.4.2 기본 커질 때: ${bUp.joinToString(" → ") { "%.2f".format(it) }}")
        line("- 0.4.2 기본 작아질 때: ${bDown.joinToString(" → ") { "%.2f".format(it) }}")
        line()
        for (i in 1 until 6) {
            assertTrue("커질 때 $upSeg", upSeg[i] > upSeg[i - 1] + 0.1f)
            assertTrue("작아질 때 $downSeg", downSeg[i] < downSeg[i - 1] - 0.1f)
        }
    }

    @Test
    fun sameSoundDifferentGainStaysDifferent() {
        // 같은 소리를 4초 동안: 한 번은 원래 크기(-10dBFS), 한 번은 10dB 작게. 따로 돌려 끝 1초를 비교
        val loud = stereo(sound(4.0, { -10.0 }))
        val quiet = FloatArray(loud.size) { loud[it] * 0.3162f }
        fun tail(mode: HapticMode, s: HapticSettings, x: FloatArray) = mean(motor(run(mode, x, s)), 3000, 4000)
        val dl = tail(HapticMode.DIRECT, directSettings, loud); val dq = tail(HapticMode.DIRECT, directSettings, quiet)
        val ml = HapticSettings(intensity = 1f, effectsOnly = false) // 0.4.2 음악용
        val bl = tail(HapticMode.BANDS, ml, loud); val bq = tail(HapticMode.BANDS, ml, quiet)
        line("## 3. 같은 소리, 게인만 10dB 다르게(각 4초, 마지막 1초 평균)")
        line("- 소리 크기 그대로: 원래 %.2f, -10dB %.2f (차이 %.2f)".format(dl, dq, dl - dq))
        line("- 0.4.2 음악용(대역 분담, 효과음 위주 끔): 원래 %.2f, -10dB %.2f (차이 %.2f)".format(bl, bq, bl - bq))
        line()
        assertEquals(10f / 42f, dl - dq, 0.04f)
        // 감도(gainDb)는 그만큼 옮긴다: -10dB 소리에 감도 +10dB면 원래와 같다
        val p = HapticPipeline(sr, HapticMode.DIRECT, directSettings, chunkFrames = 3).also { it.gainDb = 10f }
        assertEquals(dl, mean(motor(p.processStereoAll(quiet)), 3000, 4000), 0.02f)
    }

    @Test
    fun silenceStopsQuicklyWithoutResidual() {
        val input = stereo(concat(sound(1.0, { -8.0 }), silence(1.0)))
        val steps = run(HapticMode.DIRECT, input, directSettings)
        val m = motor(steps)
        val lastOn = (0 until m.size).last { m[it] > 0f }
        val stopAt = steps.first { it.command == VibrationCommand.Stop }.index * 10
        line("## 4. 무음: 1초 소리(-8 dBFS) 뒤 무음")
        line("- 마지막으로 진동이 걸린 시각 ${lastOn}ms (소리 끝 1000ms), 멈춤 명령 ${stopAt}ms")
        line()
        assertTrue("잔진동 ${lastOn}ms", lastOn < 1000 + 100)
        assertTrue(stopAt in 1000..1100)
        assertTrue(steps.filter { it.index * 10 > 1100 }.all { it.command == null })
    }

    @Test
    fun stereoPanIsCarriedAndClampsAtCap() {
        val m = sound(1.0, { -12.0 })
        val left = run(HapticMode.DIRECT, stereo(m, 1f, 0f), directSettings).mapNotNull { it.command as? VibrationCommand.Waveform }
        val right = run(HapticMode.DIRECT, stereo(m, 0f, 1f), directSettings).mapNotNull { it.command as? VibrationCommand.Waveform }
        assertTrue(left.all { it.pan < -0.9f } && right.all { it.pan > 0.9f })
        val noSpatial = run(HapticMode.DIRECT, stereo(m, 1f, 0f), directSettings.copy(spatial = false)).mapNotNull { it.command as? VibrationCommand.Waveform }
        assertTrue(noSpatial.all { it.pan == 0f })
        // 포화: 0dBFS(상한 위)도 세기 상한을 넘지 않는다. 상한 60%면 153 이하
        val loud = run(HapticMode.DIRECT, stereo(sound(1.0, { 0.0 })), HapticSettings(intensity = 0.6f))
        assertTrue(loud.all { s -> (s.command as? VibrationCommand.Waveform)?.amplitudes?.all { it <= 153 } ?: true })
        line("## 5. 좌우: 왼쪽만 pan %.2f, 오른쪽만 pan %.2f (모터가 둘이면 출력에서 나눈다)".format(left.map { it.pan }.average(), right.map { it.pan }.average()))
        line()
    }

    @Test
    fun noAmplitudeControlUsesOnTimeRatio() {
        val levels = listOf(-6.0, -20.0, -34.0)
        val ratios = levels.map { db ->
            val mtr = motor(run(HapticMode.DIRECT, stereo(sound(1.2, { db })), HapticSettings(intensity = 1f), amplitudeControl = false))
            (200 until 1100).count { mtr[it] > 0f } / 900f
        }
        line("## 6. 진폭 제어가 없는 기기: 켜진 시간 비율 -6/-20/-34 dBFS = ${ratios.joinToString(" / ") { "%.2f".format(it) }}")
        line()
        assertTrue("$ratios", ratios[0] > ratios[1] + 0.2f && ratios[1] > ratios[2] + 0.2f)
    }

    @org.junit.After
    fun write() {
        val f = File("build/reports/haptics/direct.md")
        f.parentFile.mkdirs()
        f.appendText(report.toString()) // 테스트마다 덧붙인다
    }

    companion object {
        /** sound()의 raw 신호 RMS(0.6·0.4 사인 + ±0.35 균일 잡음) */
        val RAW_RMS = sqrt(0.6 * 0.6 / 2 + 0.4 * 0.4 / 2 + 0.35 * 0.35 / 3)

        @JvmStatic
        @org.junit.BeforeClass
        fun clear() {
            File("build/reports/haptics/direct.md").apply { parentFile.mkdirs(); writeText("# 소리 크기 그대로(0.4.3) 검증 수치\n\n") }
        }
    }
}
