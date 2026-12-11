package app.soundalive.core

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.PI
import kotlin.math.log10
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * "일률적으로 진동한다"의 원인을 수치로 본다. 결과는 app/build/reports/haptics/analysis.md에 쓴다.
 *
 * 기기 조건(SM-F958N 진단 값): 모터 하나, 세기 제어 됨, 엔벨로프·주파수 제어 없음, primitive 8종 됨.
 * 그래서 0.2.0의 자동 선택은 AMPLITUDE 방식이었다.
 */
class UniformityAnalysisTest {
    private val sr = 48_000
    private val out = StringBuilder()

    private fun line(s: String = "") { out.appendLine(s) }

    private fun burst(freq: Double, rmsDb: Double, sec: Double = 0.15): FloatArray {
        val amp = 10.0.pow(rmsDb / 20) * sqrt(2.0)
        val n = (sec * sr).toInt()
        return FloatArray(n) { i ->
            val t = i.toDouble() / sr
            val env = minOf(1.0, t / 0.003) * minOf(1.0, (sec - t) / 0.01)
            (amp * env * sin(2 * PI * freq * t)).toFloat()
        }
    }

    private fun Double.pow(e: Double) = Math.pow(this, e)

    private fun silence(sec: Double) = FloatArray((sec * sr).toInt())

    private fun concat(vararg parts: FloatArray): FloatArray {
        val o = FloatArray(parts.sumOf { it.size }); var k = 0
        for (p in parts) { p.copyInto(o, k); k += p.size }
        return o
    }

    /** 명령 흐름을 1ms 단위 "모터에 걸린 목표 세기"로 펼친다. 새 명령은 이전 것을 대체한다. */
    private fun commanded(steps: List<HapticPipeline.Step>, frameMs: Int = 10): FloatArray {
        val total = steps.size * frameMs + 200
        val a = FloatArray(total)
        var cursor = 0
        fun fillFrom(start: Int, values: List<Pair<Long, Float>>) {
            var t = start
            for ((ms, v) in values) {
                for (k in 0 until ms.toInt()) if (t + k < total) a[t + k] = v
                t += ms.toInt()
            }
            for (k in t until total) a[k] = 0f
        }
        steps.forEach { st ->
            val start = (st.index * frameMs).toInt()
            when (val c = st.command) {
                is VibrationCommand.Waveform -> fillFrom(start, c.timingsMs.indices.map { c.timingsMs[it] to c.amplitudes[it] / 255f })
                is VibrationCommand.Pulse -> fillFrom(start, listOf(c.durationMs to 1f))
                is VibrationCommand.Primitive -> fillFrom(start, listOf(c.kind.defaultDurationMs to c.scale))
                is VibrationCommand.Composition -> fillFrom(start, c.parts.flatMap { listOf(it.delayMs.toLong() to 0f, it.kind.defaultDurationMs to it.scale) })
                is VibrationCommand.Envelope -> fillFrom(start, c.points.map { it.durationMs to it.intensity })
                is VibrationCommand.Frequency -> fillFrom(start, c.points.map { it.durationMs to it.amplitude })
                VibrationCommand.Stop -> fillFrom(start, emptyList())
                null -> {}
            }
            cursor = start
        }
        return a
    }

    /**
     * LRA 모터의 세기 반응을 1차 저역 통과로 흉내 낸다. 시간 상수 τ ≈ Q/(π·f0).
     * 이 기기는 공진·Q를 알려 주지 않아(NaN) 흔한 LRA 값(f0 150~240Hz, Q 5~20)에서 고른 τ=15ms로 본다.
     */
    private fun motor(a: FloatArray, tauMs: Double = 15.0): FloatArray {
        val k = (1.0 / (tauMs + 1.0)).toFloat()
        val o = FloatArray(a.size); var y = 0f
        for (i in a.indices) { y += k * (a[i] - y); o[i] = y }
        return o
    }

    private fun db(x: Double) = if (x <= 1e-6) -120.0 else 20 * log10(x)

    @Test
    fun analyze() {
        line("# 0.2.0이 일률적으로 느껴지는 원인 수치 (JVM 시뮬레이션)")
        line()
        line("세기 상한 70%(기본값). 0.2.0 기본 설정 = AMPLITUDE 방식 + 효과음 위주 켬 + 음높이 질감 켬.")
        line()

        // 1) 다이내믹 레인지: 80Hz 저음 타격을 -6, -16, -26, -36 dBFS로
        val levels = listOf(-6.0, -16.0, -26.0, -36.0)
        val x = concat(*levels.flatMap { listOf(burst(80.0, it), silence(0.45)) }.toTypedArray())
        line("## 1. 다이내믹 레인지: 같은 저음 타격을 10dB씩 작게")
        line()
        line("| 방식 | " + levels.joinToString(" | ") { "${it.toInt()}dBFS" } + " | 30dB 입력 차이 → 출력 차이 |")
        line("|---|" + levels.joinToString("") { "---|" } + "---|")
        val results = mutableMapOf<String, List<Double>>()
        for ((name, mode, eff) in listOf(
            Triple("0.2.0 AMPLITUDE(효과음 위주 켬)", HapticMode.AMPLITUDE, true),
            Triple("0.2.0 AMPLITUDE(효과음 위주 끔)", HapticMode.AMPLITUDE, false),
            Triple("0.3.0 BANDS(효과음 위주 끔)", HapticMode.BANDS, false),
            Triple("0.4.1 BANDS 체감 곡선(효과음 위주 끔)", HapticMode.BANDS, false),
        )) {
            val steps = HapticPipeline(sr, mode, settingsFor(name, eff)).processAll(x)
            val seg = (0.6 * 100).toInt()
            val peaks = levels.indices.map { i ->
                val part = steps.subList(i * seg, minOf((i + 1) * seg, steps.size))
                val prim = part.mapNotNull { (it.command as? VibrationCommand.Primitive)?.scale }.maxOrNull() ?: 0f
                maxOf(part.maxOf { it.frame.amplitude }, prim).toDouble()
            }
            results[name] = peaks
            line("| $name | " + peaks.joinToString(" | ") { "%.2f".format(it) } + " | %.1f dB |".format(db(peaks[0]) - db(peaks[3].coerceAtLeast(1e-6))))
        }
        line()
        line("0.2.0은 입력 크기를 -60~-6dB 눈금으로 0~1에 펴고 0.8제곱을 한 뒤 상한을 곱한다. 그래서 입력 30dB 차이가 출력 몇 dB로 줄어든다(위 표). 큰 소리와 작은 소리가 비슷한 세기로 나온다.")
        line()

        // 2) 대역 구분: 같은 크기의 80Hz, 400Hz, 1.5kHz, 5kHz 타격
        val freqs = listOf(80.0, 400.0, 1500.0, 5000.0)
        val y = concat(*freqs.flatMap { listOf(burst(it, -12.0), silence(0.45)) }.toTypedArray())
        line("## 2. 대역 구분: 같은 크기(-12dBFS)의 80Hz / 400Hz / 1.5kHz / 5kHz 타격")
        line()
        line("| 방식 | " + freqs.joinToString(" | ") { "${it.toInt()}Hz" } + " |")
        line("|---|---|---|---|---|")
        for ((name, mode) in listOf("0.2.0 AMPLITUDE" to HapticMode.AMPLITUDE, "0.3.0 BANDS" to HapticMode.BANDS)) {
            val steps = HapticPipeline(sr, mode, HapticSettings(effectsOnly = false)).processAll(y)
            val motorOut = motor(commanded(steps))
            val seg = 60
            val cells = freqs.indices.map { i ->
                val part = steps.subList(i * seg, minOf((i + 1) * seg, steps.size))
                val kinds = part.mapNotNull { (it.command as? VibrationCommand.Primitive)?.kind?.label }.distinct()
                val m = motorOut.copyOfRange(i * seg * 10, minOf((i + 1) * seg * 10, motorOut.size)).maxOrNull() ?: 0f
                "모터 최대 %.2f".format(m) + if (kinds.isNotEmpty()) ", ${kinds.joinToString("+")}" else ", 세기 파형만"
            }
            line("| $name | " + cells.joinToString(" | ") + " |")
        }
        line()

        // 3) 질감(10ms/5ms 출렁임)이 모터에서 남는가
        line("## 3. 음높이 질감이 모터에서 남는 정도")
        line()
        line("0.2.0은 높은 소리를 5ms마다 세게/약하게, 중간 소리를 10ms마다 번갈아 낸다. 명령한 세기의 출렁임과, LRA 반응(τ=15ms)을 거친 뒤 남는 출렁임:")
        line()
        line("| 소리 | 명령 출렁임(최대-최소) | 모터 뒤 출렁임 | 남는 비율 |")
        line("|---|---|---|---|")
        for ((label, f) in listOf("400Hz(중간, 10ms 번갈아)" to 700.0, "5kHz(높음, 5ms 번갈아)" to 5000.0)) {
            val z = concat(silence(0.1), burst(f, -8.0, 0.6))
            val steps = HapticPipeline(sr, HapticMode.AMPLITUDE, HapticSettings(effectsOnly = false)).processAll(z)
            val c = commanded(steps)
            val m = motor(c)
            val from = 350; val to = 600 // 안정된 구간(ms)
            val cr = c.copyOfRange(from, to); val mr = m.copyOfRange(from, to)
            val cd = cr.max() - cr.min(); val md = mr.max() - mr.min()
            line("| $label | %.2f | %.2f | %.0f%% |".format(cd, md, if (cd > 0) md / cd * 100 else 0f))
        }
        line()

        // 4) 효과음 위주가 음악을 얼마나 누르나
        line("## 4. 음악+효과음 시험 소리: 진동이 나는 구간")
        line()
        line("| 방식 | 진동 나는 구간 비율 | 그 구간 세기 평균 | 세기 표준편차 | vibrate() 호출/초 |")
        line("|---|---|---|---|---|")
        val music = TestSound.MUSIC_AND_EFFECTS.synthesize(sr)
        for ((name, mode, eff) in listOf(
            Triple("0.2.0 AMPLITUDE 효과음 위주 켬", HapticMode.AMPLITUDE, true),
            Triple("0.2.0 AMPLITUDE 효과음 위주 끔", HapticMode.AMPLITUDE, false),
            Triple("0.3.0 BANDS 효과음 위주 켬(게임)", HapticMode.BANDS, true),
            Triple("0.3.0 BANDS 효과음 위주 끔(음악)", HapticMode.BANDS, false),
            Triple("0.4.1 BANDS 체감 곡선 효과음 위주 켬(게임)", HapticMode.BANDS, true),
            Triple("0.4.1 BANDS 체감 곡선 효과음 위주 끔(음악)", HapticMode.BANDS, false),
        )) {
            val steps = HapticPipeline(sr, mode, settingsFor(name, eff)).processAll(music)
            val m = motor(commanded(steps))
            val on = m.filter { it > 0.03f }
            val mean = if (on.isEmpty()) 0.0 else on.average()
            val sd = if (on.isEmpty()) 0.0 else sqrt(on.map { (it - mean) * (it - mean) }.average())
            val calls = steps.count { it.command != null && it.command != VibrationCommand.Stop } / (steps.size / 100.0)
            line("| $name | %.0f%% | %.2f | %.2f | %.0f |".format(on.size * 100.0 / m.size, mean, sd, calls))
        }
        line()

        File("build/reports/haptics").mkdirs()
        File("build/reports/haptics/analysis.md").writeText(out.toString())
        println(out)

        // 회귀 방지: 새 방식은 30dB 입력 차이를 20dB 넘게 지킨다(0.2.0은 그러지 못했다).
        val bands = results["0.3.0 BANDS(효과음 위주 끔)"]!!
        val old = results["0.2.0 AMPLITUDE(효과음 위주 끔)"]!!
        assertTrue(db(bands[0]) - db(bands[3].coerceAtLeast(1e-6)) > 20)
        assertTrue(db(old[0]) - db(old[3].coerceAtLeast(1e-6)) < 10)
    }

    /** 0.3.0 행은 그때 곡선(dB 1:1)·엔진 층 없이, 0.4.1 행은 지금 기본값으로 */
    private fun settingsFor(name: String, eff: Boolean) =
        if (name.startsWith("0.4")) HapticSettings(effectsOnly = eff)
        else HapticSettings(effectsOnly = eff, curve = IntensityCurve(IntensityCurve.Kind.LINEAR_DB), rumble = 0f, hitGapMs = 0)
}
