package app.soundalive.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * 음높이로 구분(0.4.4): 실제 캡처와 같은 경로(스테레오 PCM → [HapticPipeline.processStereo] → 최종 명령)에
 * 같은 크기 다른 음높이, 같은 음높이 다른 크기, 무음, 잡음, 복합음을 넣고 최종 명령에서 펄스 시작 시각·세기를 잰다.
 * 결과: app/build/reports/haptics/pitch.md
 */
class PitchModeTest {
    private val sr = 48_000
    private val settings = HapticSettings(intensity = 1f)

    private fun stereo(m: FloatArray, left: Float = 1f, right: Float = 1f) = FloatArray(m.size * 2) { i -> m[i / 2] * if (i % 2 == 0) left else right }

    private fun run(m: FloatArray, rate: Int = sr, s: HapticSettings = settings, mode: HapticMode = HapticMode.PITCH, amplitudeControl: Boolean = true) =
        HapticPipeline(rate, mode, s, chunkFrames = 3, amplitudeControl = amplitudeControl).processStereoAll(stereo(m))

    data class Pulse(val atMs: Int, val amp: Int, val onMs: Int = 0)

    /** 펄스 명령 → (시작 시각, 진폭). 명령은 그 10ms 구간이 끝날 때 나간다고 본다 */
    private fun pulses(steps: List<HapticPipeline.Step>): List<Pulse> = steps.mapNotNull { st ->
        val c = st.command as? VibrationCommand.Waveform ?: return@mapNotNull null
        val start = (st.index * 10).toInt()
        if (c.amplitudes.size == 2 && c.amplitudes[0] == 0) Pulse(start + c.timingsMs[0].toInt(), c.amplitudes[1], c.timingsMs[1].toInt())
        else Pulse(start, c.amplitudes[0], c.timingsMs[0].toInt())
    }

    private fun median(v: List<Double>): Double = v.sorted().let { if (it.isEmpty()) Double.NaN else it[it.size / 2] }

    /** [from, to) ms 안의 펄스 간격 가운데값과 진폭 평균 */
    private fun stats(ps: List<Pulse>, from: Int, to: Int): Pair<Double, Double> {
        val inside = ps.filter { it.atMs in from until to }
        val gaps = inside.zipWithNext { a, b -> (b.atMs - a.atMs).toDouble() }
        return median(gaps) to inside.map { it.amp.toDouble() }.average()
    }

    private fun tone(sec: Double, hz: Double, db: Double, rate: Int = sr): FloatArray {
        val n = (sec * rate).toInt()
        val rawRms = sqrt((1 + 0.25 + 0.0625) / 2)
        val g = 10.0.pow(db / 20) / rawRms
        return FloatArray(n) { i ->
            val t = i.toDouble() / rate
            ((sin(2 * PI * hz * t) + 0.5 * sin(4 * PI * hz * t) + 0.25 * sin(6 * PI * hz * t)) * g).toFloat()
        }
    }

    private fun noise(sec: Double, db: Double, lowpassHz: Double? = null, seed: Int = 3): FloatArray {
        val rnd = Random(seed)
        val n = (sec * sr).toInt()
        val lp1 = lowpassHz?.let { Biquad.lowPass(sr, it) }
        val lp2 = lowpassHz?.let { Biquad.lowPass(sr, it) }
        val x = FloatArray(n) { val w = (rnd.nextDouble() * 2 - 1).toFloat(); if (lp1 != null) lp2!!.process(lp1.process(w)) else w }
        return scaleTo(x, db)
    }

    private fun scaleTo(x: FloatArray, db: Double): FloatArray {
        val rms = sqrt(x.sumOf { it.toDouble() * it } / x.size)
        val g = (10.0.pow(db / 20) / rms).toFloat()
        for (i in x.indices) x[i] *= g
        return x
    }

    private fun concat(vararg parts: FloatArray): FloatArray {
        val o = FloatArray(parts.sumOf { it.size }); var k = 0
        for (p in parts) { p.copyInto(o, k); k += p.size }
        return o
    }

    private fun silence(sec: Double) = FloatArray((sec * sr).toInt())

    /** 구간 안 프레임의 추정 음높이 가운데값(0 = 음높이 없음) */
    private fun f0(steps: List<HapticPipeline.Step>, fromMs: Int, toMs: Int) = median(steps.filter { it.index * 10 in fromMs until toMs }.map { it.features.f0Hz.toDouble() })

    @Test
    fun sameLevelDifferentPitchChangesIntervalOnly() {
        val notes = listOf(80.0, 160.0, 200.0, 320.0, 500.0, 640.0, 1000.0)
        val x = TestSoundSynth(sr).toneSequence(notes.map { it to -16.0 })
        val steps = run(x)
        val ps = pulses(steps)
        val direct = run(x, mode = HapticMode.DIRECT)
        line("## 같은 크기(-16dBFS) 다른 음높이")
        line("| 음 | 추정 음높이 | 대역 무게중심(기존 pitch) | 펄스 간격(ms) | 기대 간격 | 진폭(0..255) | 소리 크기 그대로 진폭 |")
        line("|---|---|---|---|---|---|---|")
        val rows = notes.mapIndexed { k, hz ->
            val from = k * 1100 + 150; val to = k * 1100 + 780 // 끝 10ms 내림 제외
            val (gap, amp) = stats(ps, from, to)
            val est = f0(steps, from, to)
            val centroid = steps.filter { it.index * 10 in from until to }.map { it.features.pitch.toDouble() }.average()
            val expect = PitchPlanner.periodFor(PitchPlanner.position(hz.toFloat())).toDouble()
            val dAmp = direct.filter { it.index * 10 in from until to }.mapNotNull { it.command as? VibrationCommand.Waveform }.flatMap { it.amplitudes.toList() }.average()
            line("| %.0f Hz | %.1f Hz | %.2f | %.0f | %.0f | %.0f | %.0f |".format(hz, est, centroid, gap, expect, amp, dAmp))
            assertEquals("음높이 추정 $hz", hz, est, hz * 0.03)
            assertEquals("간격 $hz", expect, gap, maxOf(expect * 0.12, 6.0))
            Triple(gap, amp, centroid)
        }
        // 음이 높을수록 간격이 짧다(같은 대역 안의 200 vs 320 vs 500Hz도)
        rows.zipWithNext { a, b -> assertTrue("간격이 줄어야 함 ${a.first} → ${b.first}", b.first < a.first) }
        // 세기는 같다(같은 크기)
        val amps = rows.map { it.second }
        assertTrue("같은 크기면 세기 같음 $amps", amps.max() - amps.min() <= 3.0)
        flush("pitch.md")
    }

    @Test
    fun samePitchDifferentLevelChangesStrengthOnly() {
        val levels = listOf(-6.0, -16.0, -26.0, -36.0)
        val x = TestSoundSynth(sr).toneSequence(levels.map { 220.0 to it })
        line("## 같은 음높이(220Hz) 다른 크기(0.4.5 강약)")
        line("| 크기 | 세기 상한 | 펄스 간격(ms) | 진폭(0..255) | 펄스 길이(ms) | 진폭×길이 | 0.4.4 진폭 | 0.4.4 길이 | 진폭 제어 없음: 길이 |")
        line("|---|---|---|---|---|---|---|---|---|")
        for (cap in listOf(1f, 0.7f)) {
            val st = HapticSettings(intensity = cap)
            val ps = pulses(run(x, s = st))
            val onOff = pulses(run(x, s = st, amplitudeControl = false))
            val rows = levels.mapIndexed { k, db ->
                val from = k * 1100 + 150; val to = k * 1100 + 780
                val inside = ps.filter { it.atMs in from until to }
                val (gap, amp) = stats(ps, from, to)
                val on = median(inside.map { it.onMs.toDouble() })
                val onNoAmp = median(onOff.filter { it.atMs in from until to }.map { it.onMs.toDouble() })
                val loud = PitchPlanner.loudnessTarget(db.toFloat(), st)
                val old = DirectPlanner.toAmp(loud * cap)
                val oldOn = PitchPlanner.pulseLengthMs044(PitchPlanner.periodFor(PitchPlanner.position(220f)))
                line("| %.0f dBFS | %.0f%% | %.0f | %.0f | %.0f | %.0f | %d | %d | %.0f |".format(db, cap * 100, gap, amp, on, amp * on, old, oldOn, onNoAmp))
                listOf(gap, amp, on, onNoAmp)
            }
            val gaps = rows.map { it[0] }
            assertTrue("같은 음높이면 간격 같음 $gaps", gaps.max() - gaps.min() <= 6.0)
            rows.zipWithNext { a, b ->
                assertTrue("작아지면 진폭 약해짐", b[1] < a[1] - 10)
                assertTrue("작아지면 펄스 짧아짐", b[2] < a[2] - 5)
                assertTrue("진폭 제어가 없어도 길이로 구분", b[3] < a[3] - 5)
            }
            // 안전: 세기 상한
            assertTrue(ps.all { it.amp <= (255 * cap).toInt() + 1 })
            // 강(−6)과 약(−36)의 진폭×길이 차이가 0.4.4(진폭만, 3.5배)보다 크게
            val energy = rows.map { it[1] * it[2] }
            assertTrue("강약 차이 ${energy.first() / energy.last()}", energy.first() / energy.last() > 8)
            assertTrue("진폭 제어 없을 때 길이 차이", rows.first()[3] / rows.last()[3] >= 3)
        }
        flush("pitch-level.md")
    }

    /**
     * 진단(0.4.4 피드백 "세기가 전혀 안 느껴짐"): 기본 세기 상한 70%, 흔한 게임 소리 크기(-10/-20/-30dBFS)에서
     * 자동(소리 크기 그대로)·0.4.4 음높이·0.4.5 음높이가 모터에 넣는 값. 높은음(880Hz)은 펄스가 짧아 차이가 더 작았다.
     */
    @Test
    fun diagnosisAtDefaultCap() {
        val st = HapticSettings(intensity = 0.7f)
        line("## 진단: 세기 상한 70%(기본), 흔한 게임 소리 크기")
        line("| 크기 | 자동(소리 크기 그대로) 진폭 | 0.4.4 220Hz 진폭/길이 | 0.4.4 880Hz 진폭/길이 | 0.4.5 220Hz 진폭/길이 | 0.4.5 880Hz 진폭/길이 |")
        line("|---|---|---|---|---|---|")
        val rows = listOf(-10f, -20f, -30f).map { db ->
            val l = PitchPlanner.loudnessTarget(db, st)
            val s2 = PitchPlanner.strengthOf(l)
            val p220 = PitchPlanner.periodFor(PitchPlanner.position(220f)); val p880 = PitchPlanner.periodFor(PitchPlanner.position(880f))
            val oldA = DirectPlanner.toAmp(l * 0.7f); val newA = DirectPlanner.toAmp(PitchPlanner.amplitudeOf(s2, 0.7f))
            val o220 = PitchPlanner.pulseLengthMs044(p220); val o880 = PitchPlanner.pulseLengthMs044(p880)
            val n220 = PitchPlanner.pulseLengthMs(p220, s2); val n880 = PitchPlanner.pulseLengthMs(p880, s2)
            line("| %.0f dBFS | %d | %d / %dms | %d / %dms | %d / %dms | %d / %dms |".format(db, oldA, oldA, o220, oldA, o880, newA, n220, newA, n880))
            listOf(oldA * o880.toDouble(), newA * n880.toDouble(), oldA.toDouble())
        }
        val oldRatio = rows.first()[0] / rows.last()[0]; val newRatio = rows.first()[1] / rows.last()[1]
        line("- -10dBFS 대 -30dBFS, 880Hz 펄스 하나의 진폭×길이: 0.4.4 %.1f배 → 0.4.5 %.1f배".format(oldRatio, newRatio))
        line("- 자동(소리 크기 그대로)은 바꾸지 않았다: 같은 범위에서 진폭 %.0f → %.0f(%.1f배, 이어지는 진동)".format(rows.first()[2], rows.last()[2], rows.first()[2] / rows.last()[2]))
        assertTrue(newRatio > oldRatio * 2)
        flush("pitch-diagnosis.md")
    }

    @Test
    fun silenceStopsPromptlyAndRestartsAtOnce() {
        val x = concat(tone(1.0, 110.0, -12.0), silence(1.0), tone(0.5, 110.0, -12.0))
        val steps = run(x)
        val ps = pulses(steps)
        val inSilence = steps.filter { it.index * 10 in 1060 until 2000 && it.command != null && it.command !is VibrationCommand.Stop }
        assertTrue("무음 중 펄스 없음 $inSilence", inSilence.isEmpty())
        // 마지막 펄스는 소리 끝 전에 시작하고, 펄스가 울리던 중이면 소리가 멎은 직후 멈춤이 나간다
        val last = ps.filter { it.atMs < 2000 }.maxOf { it.atMs }
        assertTrue(last <= 1000)
        val endOfSound = steps.filter { it.index * 10 in 1000 until 1100 }
        val lastOn = last + ps.filter { it.atMs < 2000 }.maxBy { it.atMs }.onMs
        if (lastOn > 1010) assertTrue("울리던 펄스 멈춤", endOfSound.any { it.command is VibrationCommand.Stop })
        // 다시 소리가 나면 첫 펄스는 30ms 안에(분석 창이 차는 시간 포함)
        val restart = ps.first { it.atMs >= 2000 }.atMs
        line("## 무음")
        line("- 마지막 펄스 시작 %d ms, 펄스 끝 %d ms, 소리 끝 1000 ms. 무음 중 명령 %d개. 다시 시작한 소리(2000 ms)의 첫 펄스 %d ms".format(last, lastOn, inSilence.size, restart))
        assertTrue("다시 시작 $restart", restart <= 2030)
        flush("pitch-silence.md")
    }

    @Test
    fun noiseUsesBrightnessAndDoesNotFlap() {
        val white = noise(1.5, -16.0)
        val rumble = noise(1.5, -16.0, lowpassHz = 120.0)
        val sw = run(white); val sr2 = run(rumble)
        val (gw, _) = stats(pulses(sw), 200, 1500)
        val (gr, _) = stats(pulses(sr2), 200, 1500)
        val gapsW = pulses(sw).filter { it.atMs in 200 until 1500 }.zipWithNext { a, b -> (b.atMs - a.atMs).toDouble() }
        val gapsR = pulses(sr2).filter { it.atMs in 200 until 1500 }.zipWithNext { a, b -> (b.atMs - a.atMs).toDouble() }
        val tonalW = sw.filter { it.index in 20 until 150 }.count { it.features.f0Hz > 0 }
        val tonalR = sr2.filter { it.index in 20 until 150 }.count { it.features.f0Hz > 0 }
        line("## 잡음")
        line("- 백색 잡음: 음높이로 본 구간 %d/130, 간격 가운데 %.0f ms(범위 %.0f~%.0f)".format(tonalW, gw, gapsW.min(), gapsW.max()))
        line("- 120Hz 아래 잡음(우르릉): 음높이로 본 구간 %d/130, 간격 가운데 %.0f ms(범위 %.0f~%.0f)".format(tonalR, gr, gapsR.min(), gapsR.max()))
        assertTrue("백색 잡음은 음높이 없음", tonalW <= 13)
        assertTrue("우르릉이 쉭보다 느림 $gr vs $gw", gr > gw * 1.8)
        // 간격이 들쭉날쭉하지 않다(10ms 구간 경계 반올림 오차 포함 ±20%)
        assertTrue("백색 잡음 간격 안정 $gapsW", gapsW.max() <= gw * 1.2 + 2 && gapsW.min() >= gw * 0.8 - 2)
        assertTrue("우르릉 간격 안정 $gapsR", gapsR.max() <= gr * 1.25 + 2 && gapsR.min() >= gr * 0.75 - 2)
        flush("pitch-noise.md")
    }

    @Test
    fun complexSoundsFollowDominantFundamental() {
        line("## 복합음")
        // 기본음이 약하고 2~5배음이 센 200Hz 음 → 200Hz(400Hz가 아님)
        val weakFund = FloatArray((1.0 * sr).toInt()) { i ->
            val t = i.toDouble() / sr
            (0.1 * sin(2 * PI * 200 * t) + sin(2 * PI * 400 * t) + 0.8 * sin(2 * PI * 600 * t) + 0.6 * sin(2 * PI * 800 * t) + 0.4 * sin(2 * PI * 1000 * t)).toFloat()
        }.let { scaleTo(it, -16.0) }
        val a = f0(run(weakFund), 150, 950)
        line("- 기본음이 약한 200Hz 배음 묶음 → %.1f Hz".format(a))
        assertEquals(200.0, a, 6.0)

        // 화음 220 + 330Hz(5도) → 공통 주기 110Hz. 높은 음(330)을 고르지 않는다
        val chord = FloatArray((1.0 * sr).toInt()) { i -> val t = i.toDouble() / sr; (sin(2 * PI * 220 * t) + sin(2 * PI * 330 * t)).toFloat() }.let { scaleTo(it, -16.0) }
        val cs = run(chord)
        val c = f0(cs, 150, 950)
        val cg = pulses(cs).filter { it.atMs in 150 until 950 }.zipWithNext { p, q -> (q.atMs - p.atMs).toDouble() }
        line("- 화음 220+330Hz → %.1f Hz, 간격 %.0f~%.0f ms".format(c, cg.min(), cg.max()))
        assertTrue("화음은 낮은 쪽 이하 $c", c in 100.0..225.0)
        assertTrue("화음 간격 안정 $cg", cg.max() - cg.min() <= 15)

        // 잡음 위의 음(SNR 10dB) → 음을 따른다
        val tn = tone(1.0, 330.0, -16.0).also { val n = noise(1.0, -26.0); for (i in it.indices) it[i] += n[i] }
        val t = f0(run(tn), 150, 950)
        line("- 330Hz 음 + 10dB 작은 잡음 → %.1f Hz".format(t))
        assertEquals(330.0, t, 10.0)

        // 글리산도 100 → 800Hz(2초): 간격이 계속 줄고 튀지 않는다
        var ph = 0.0
        val gl = FloatArray((2.0 * sr).toInt()) { i ->
            val hz = 100.0 * 8.0.pow(i.toDouble() / (2.0 * sr))
            ph += 2 * PI * hz / sr
            sin(ph).toFloat()
        }.let { scaleTo(it, -16.0) }
        val gs = pulses(run(gl)).filter { it.atMs in 100 until 2000 }
        val gaps = gs.zipWithNext { p, q -> (q.atMs - p.atMs).toDouble() }
        line("- 글리산도 100→800Hz: 간격 %s ms".format(gaps.joinToString(" ") { "%.0f".format(it) }))
        gaps.zipWithNext { p, q -> assertTrue("글리산도 간격이 늘지 않음(10ms 반올림 허용) $gaps", q <= p + 10) }
        assertTrue(gaps.first() > gaps.last() * 2)
        flush("pitch-complex.md")
    }

    @Test
    fun sampleRatesAndOddBlocksAgree() {
        // 44.1kHz와 48kHz에서 같은 음은 같은 간격
        val g48 = stats(pulses(run(tone(1.0, 300.0, -16.0))), 150, 950).first
        val g44 = stats(pulses(run(tone(1.0, 300.0, -16.0, 44_100), rate = 44_100)), 150, 950).first
        line("## 표본율·블록")
        line("- 300Hz 간격: 48kHz %.0f ms, 44.1kHz %.0f ms".format(g48, g44))
        assertEquals(g48, g44, 3.0)
        // 아무 길이로 나눠 넣어도 같은 명령
        val x = stereo(TestSoundSynth(sr).toneSequence(listOf(110.0 to -12.0, 440.0 to -20.0)))
        val whole = HapticPipeline(sr, HapticMode.PITCH, settings).processStereoAll(x).map { it.command?.let(::sig) }
        val p = HapticPipeline(sr, HapticMode.PITCH, settings)
        val streamed = ArrayList<String?>()
        var off = 0; val total = x.size / 2
        while (off < total) { val n = minOf(331, total - off); p.processStereo(x, off, n) { streamed.add(it.command?.let(::sig)) }; off += n }
        assertEquals(whole, streamed)
        flush("pitch-rates.md")
    }

    private fun sig(c: VibrationCommand) = when (c) {
        is VibrationCommand.Waveform -> c.timingsMs.joinToString(",") + "/" + c.amplitudes.joinToString(",")
        else -> c.javaClass.simpleName
    }

    @Test
    fun capPanAndNoAmplitudeControl() {
        val loud = run(tone(1.0, 200.0, 0.0), s = HapticSettings(intensity = 0.6f)).mapNotNull { it.command as? VibrationCommand.Waveform }
        assertTrue(loud.isNotEmpty() && loud.all { w -> w.amplitudes.all { it <= 153 } })
        val left = HapticPipeline(sr, HapticMode.PITCH, settings).processStereoAll(stereo(tone(0.6, 200.0, -12.0), 1f, 0f)).mapNotNull { it.command as? VibrationCommand.Waveform }
        assertTrue(left.all { it.pan < -0.9f })
        // 진폭 제어가 없어도 같은 펄스 간격(켜짐/꺼짐)
        val x = tone(1.0, 400.0, -16.0)
        assertEquals(stats(pulses(run(x)), 150, 950).first, stats(pulses(run(x, amplitudeControl = false)), 150, 950).first, 0.1)
    }

    @Test
    fun costPerFrameIsSmall() {
        val x = stereo(TestSoundSynth(sr).toneSequence(listOf(80.0 to -16.0, 640.0 to -16.0), noteSec = 2.0))
        val p = HapticPipeline(sr, HapticMode.PITCH, settings)
        p.processStereoAll(x) // JIT 데우기
        p.reset()
        val t0 = System.nanoTime()
        val n = p.processStereoAll(x).size
        val perFrameMs = (System.nanoTime() - t0) / 1e6 / n
        val baseline = HapticPipeline(sr, HapticMode.DIRECT, settings).let { it.processStereoAll(x); it.reset(); val s0 = System.nanoTime(); it.processStereoAll(x); (System.nanoTime() - s0) / 1e6 / n }
        line("## 계산량(JVM, 이 PC)")
        line("- 10ms 구간당 음높이로 구분 %.3f ms, 소리 크기 그대로 %.3f ms".format(perFrameMs, baseline))
        assertTrue("구간당 $perFrameMs ms", perFrameMs < 2.0)
        flush("pitch-cost.md")
    }

    private val report = StringBuilder()
    private fun line(s: String = "") { report.appendLine(s) }
    private fun flush(name: String) {
        val dir = File("build/reports/haptics").apply { mkdirs() }
        File(dir, name).writeText(report.toString())
        println(report)
    }
}
