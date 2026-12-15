package app.soundalive.core

import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin
import kotlin.random.Random

/**
 * 앱 안에서 직접 합성하는 시험용 소리. 녹음이나 게임 소리를 쓰지 않는다.
 * 같은 이름이면 언제나 같은 표본을 낸다(난수 씨앗 고정).
 */
enum class TestSound(val label: String, val description: String) {
    EXPLOSION("폭발", "낮은 쿵 소리와 길게 꼬리를 끄는 잡음"),
    PUNCH("타격", "짧은 딱 소리와 80Hz 저음 울림"),
    GUNSHOT("총성", "아주 짧고 날카로운 잡음 터짐 세 번"),
    ENGINE("엔진", "40Hz 근처에서 웅웅 떨리는 연속음"),
    ENGINE_REV("엔진 가속", "공회전 → 가속(점화 30→180Hz) → 감속. 폭발마다 세기가 조금씩 다른 배기 떨림"),
    FOOTSTEPS("발소리", "부드러운 저음 쿵이 일정한 간격으로 여섯 번"),
    MIX("섞어서", "엔진 위로 타격·총성·폭발이 차례로"),
    PITCH_STEPS("음높이 계단", "60Hz → 150 → 400 → 1000 → 3000Hz 짧은 음, 낮은 것부터 높은 것까지"),
    LEFT_RIGHT("좌우", "왼쪽 발소리 셋, 오른쪽 발소리 셋, 왼쪽 총성, 오른쪽 총성(스테레오)"),
    MUSIC_AND_EFFECTS("음악+효과음", "계속 깔리는 화음·베이스 위로 2초, 3.5초에 타격과 폭발"),
    PITCH_SAME_LEVEL("같은 크기 다른 음높이", "같은 크기(-16dBFS)의 80 → 160 → 320 → 640 → 1000Hz 음을 0.8초씩. 음높이로 구분 방식에서 간격만 달라져야 함"),
    LEVEL_SAME_PITCH("같은 음높이 다른 크기", "220Hz 음을 -6 → -16 → -26dBFS로 0.8초씩. 음높이로 구분 방식에서 세기만 달라져야 함"),
    ;

    /** 모노 표본. 스테레오로 만든 소리는 좌우를 섞는다. */
    fun synthesize(sampleRate: Int = 48_000): FloatArray {
        val st = synthesizeStereo(sampleRate)
        return FloatArray(st.size / 2) { (st[2 * it] + st[2 * it + 1]) * 0.5f }
    }

    /** 스테레오 인터리브(L, R, ...) 표본. */
    fun synthesizeStereo(sampleRate: Int = 48_000): FloatArray = TestSoundSynth(sampleRate).renderStereo(this)
}

class TestSoundSynth(private val sr: Int) {

    fun renderStereo(sound: TestSound): FloatArray = when (sound) {
        TestSound.LEFT_RIGHT -> leftRight()
        else -> {
            val m = render(sound)
            FloatArray(m.size * 2) { m[it / 2] }
        }
    }

    fun render(sound: TestSound): FloatArray = when (sound) {
        TestSound.EXPLOSION -> explosion()
        TestSound.PUNCH -> repeat(punch(), times = 4, gapSec = 0.45)
        TestSound.GUNSHOT -> repeat(gunshot(), times = 3, gapSec = 0.35)
        TestSound.ENGINE -> engine(2.5)
        TestSound.ENGINE_REV -> engineRev()
        TestSound.FOOTSTEPS -> repeat(footstep(), times = 6, gapSec = 0.42)
        TestSound.MIX -> mix()
        TestSound.PITCH_STEPS -> pitchSteps()
        TestSound.LEFT_RIGHT -> render(TestSound.FOOTSTEPS) // 모노로 부를 때(쓰이지 않음)
        TestSound.MUSIC_AND_EFFECTS -> musicAndEffects()
        TestSound.PITCH_SAME_LEVEL -> toneSequence(listOf(80.0, 160.0, 320.0, 640.0, 1000.0).map { it to -16.0 })
        TestSound.LEVEL_SAME_PITCH -> toneSequence(listOf(-6.0, -16.0, -26.0).map { 220.0 to it })
    }

    /**
     * 악기 같은 음(기본음 + 2·3배음, 10ms 올림·내림)을 0.8초씩, 사이 0.3초 쉼. 크기는 RMS dBFS 그대로(정규화하지 않음).
     */
    fun toneSequence(notes: List<Pair<Double, Double>>, noteSec: Double = 0.8, gapSec: Double = 0.3): FloatArray {
        val one = (noteSec * sr).toInt()
        val step = ((noteSec + gapSec) * sr).toInt()
        val out = FloatArray(step * notes.size + sr / 5)
        // 1 : 0.5 : 0.25 배음의 RMS = sqrt((1 + 0.25 + 0.0625) / 2)
        val rawRms = kotlin.math.sqrt((1 + 0.25 + 0.0625) / 2)
        notes.forEachIndexed { k, (hz, db) ->
            val g = Math.pow(10.0, db / 20) / rawRms
            for (i in 0 until one) {
                val t = i.toDouble() / sr
                val env = minOf(1.0, t / 0.01, (noteSec - t) / 0.01)
                val v = sin(2 * PI * hz * t) + 0.5 * sin(2 * PI * 2 * hz * t) + 0.25 * sin(2 * PI * 3 * hz * t)
                out[k * step + i] = (v * g * env).toFloat()
            }
        }
        return out
    }

    /** 높이만 다른 짧은 음(빠른 시작, 0.3초 감쇠) 다섯 개. */
    fun pitchSteps(): FloatArray {
        val freqs = doubleArrayOf(60.0, 150.0, 400.0, 1000.0, 3000.0)
        val step = (0.6 * sr).toInt()
        val one = (0.35 * sr).toInt()
        val out = FloatArray(step * freqs.size + sr / 5)
        freqs.forEachIndexed { k, f ->
            for (i in 0 until one) {
                val t = i.toDouble() / sr
                val env = minOf(1.0, t / 0.005) * exp(-t * 8)
                out[k * step + i] = (sin(2 * PI * f * t) * env).toFloat()
            }
        }
        return normalize(out, 0.8f)
    }

    /** 왼쪽·오른쪽으로 치우친 발소리와 총성. 한쪽 채널에 대부분, 반대쪽에 15%. */
    fun leftRight(): FloatArray {
        val dur = 4.0
        val n = (dur * sr).toInt()
        val out = FloatArray(n * 2)
        fun place(src: FloatArray, atSec: Double, left: Boolean) {
            val start = (atSec * sr).toInt()
            val gl = if (left) 1f else 0.15f
            val gr = if (left) 0.15f else 1f
            for (i in src.indices) {
                val j = start + i
                if (j >= n) break
                out[2 * j] += src[i] * gl
                out[2 * j + 1] += src[i] * gr
            }
        }
        val step = footstep()
        normalize(step, 0.8f)
        for (k in 0 until 3) place(step, 0.2 + k * 0.4, left = true)
        for (k in 0 until 3) place(step, 1.6 + k * 0.4, left = false)
        place(gunshot(), 3.0, left = true)
        place(gunshot(), 3.5, left = false)
        return out
    }

    /** 계속 깔리는 음악(화음 패드 + 부드럽게 시작하는 베이스) 위에 효과음 두 개. */
    fun musicAndEffects(): FloatArray {
        val sec = 5.0
        val out = buf(sec)
        val chord = doubleArrayOf(220.0, 277.2, 329.6)
        val bassNotes = doubleArrayOf(55.0, 55.0, 73.4, 65.4)
        for (i in out.indices) {
            val t = i.toDouble() / sr
            var v = 0.0
            for (f in chord) v += 0.12 * sin(2 * PI * f * t)
            // 0.5초마다 바뀌는 베이스, 시작 60ms에 걸쳐 부드럽게 올라온다(타악기 아님)
            val nIdx = (t / 0.5).toInt()
            val tn = t - nIdx * 0.5
            val bf = bassNotes[nIdx % bassNotes.size]
            v += 0.3 * sin(2 * PI * bf * t) * minOf(1.0, tn / 0.06) * (0.75 + 0.25 * exp(-tn * 3))
            val fade = minOf(1.0, t / 0.3, (sec - t) / 0.3)
            out[i] = (v * fade).toFloat()
        }
        normalize(out, 0.35f)
        add(out, punch(), 2.0)
        add(out, explosion().also { for (k in it.indices) it[k] *= 0.9f }, 3.5)
        return normalize(out, 0.9f)
    }

    private fun buf(sec: Double) = FloatArray((sec * sr).toInt())

    /** 낮은 쿵(55→30Hz로 떨어지는 사인) + 저역 통과한 잡음, 지수 감쇠. */
    fun explosion(): FloatArray {
        val out = buf(2.0)
        val rnd = Random(1)
        val lp = Biquad.lowPass(sr, 400.0)
        var phase = 0.0
        for (i in out.indices) {
            val t = i.toDouble() / sr
            val f = 30 + 25 * exp(-t * 4)
            phase += 2 * PI * f / sr
            val thump = sin(phase) * exp(-t * 3.0)
            val noise = lp.process((rnd.nextFloat() * 2 - 1)) * exp(-t * 1.8)
            val attack = (t / 0.004).coerceAtMost(1.0)
            out[i] = (attack * (0.6 * thump + 1.4 * noise)).toFloat()
        }
        return normalize(out, 0.9f)
    }

    /** 2ms 딸깍 + 80Hz 감쇠 사인. */
    fun punch(): FloatArray {
        val out = buf(0.3)
        val rnd = Random(2)
        for (i in out.indices) {
            val t = i.toDouble() / sr
            val click = if (t < 0.002) (rnd.nextFloat() * 2 - 1) * (1 - t / 0.002) else 0.0
            val body = sin(2 * PI * 80 * t) * exp(-t * 18)
            out[i] = (0.7 * click + 0.8 * body).toFloat()
        }
        return normalize(out, 0.85f)
    }

    /** 고역 강조 잡음 터짐, 매우 빠른 감쇠. */
    fun gunshot(): FloatArray {
        val out = buf(0.25)
        val rnd = Random(3)
        val hp = Biquad.highPass(sr, 1500.0)
        for (i in out.indices) {
            val t = i.toDouble() / sr
            val n = rnd.nextFloat() * 2 - 1
            val sharp = hp.process(n) * exp(-t * 60)
            val low = sin(2 * PI * 120 * t) * exp(-t * 25)
            out[i] = (1.2 * sharp + 0.4 * low).toFloat()
        }
        return normalize(out, 0.9f)
    }

    /** 40Hz 톱니파 비슷한 연속음에 8Hz 떨림. */
    fun engine(sec: Double): FloatArray {
        val out = buf(sec)
        var phase = 0.0
        for (i in out.indices) {
            val t = i.toDouble() / sr
            val f = 40 + 4 * sin(2 * PI * 0.5 * t)
            phase += f / sr
            val saw = 2 * (phase - kotlin.math.floor(phase + 0.5))
            val am = 0.7 + 0.3 * sin(2 * PI * 8 * t)
            val fade = minOf(1.0, t / 0.15, (sec - t) / 0.15)
            out[i] = (saw * am * fade).toFloat()
        }
        val lp = Biquad.lowPass(sr, 300.0)
        for (i in out.indices) out[i] = lp.process(out[i])
        return normalize(out, 0.6f)
    }

    /**
     * 점화 주파수 [firingHz]를 따라가는 배기음 비슷한 소리. 점화마다 짧은 감쇠 펄스를 내고, 펄스 세기는 난수로 0.55~1.0
     * (실린더마다 다른 폭발 = 배기 떨림). 회전이 오를수록 커진다(최대 +8dB). 1.5kHz 저역 통과.
     */
    fun engineRev(): FloatArray {
        val sec = 5.0
        val out = buf(sec)
        val rnd = Random(7)
        fun firingHz(t: Double): Double = when {
            t < 1.0 -> 30.0
            t < 3.0 -> 30.0 + 150.0 * ((t - 1.0) / 2.0)
            t < 3.5 -> 180.0
            t < 4.5 -> 180.0 - 150.0 * ((t - 3.5) / 1.0)
            else -> 30.0
        }
        var phase = 0.0
        var pulseAmp = 1.0
        var sincePulse = 1.0
        val lp = Biquad.lowPass(sr, 1500.0)
        for (i in out.indices) {
            val t = i.toDouble() / sr
            val f = firingHz(t)
            phase += f / sr
            if (phase >= 1.0) { phase -= 1.0; sincePulse = 0.0; pulseAmp = 0.55 + 0.45 * rnd.nextDouble() }
            // 점화 펄스: 낮은 울림(점화 주파수의 1.5배)이 점화 간격의 약 1/3 안에 꺼진다
            val body = sin(2 * PI * 1.5 * f * sincePulse) * exp(-sincePulse * f * 3)
            sincePulse += 1.0 / sr
            val rpmGain = Math.pow(10.0, 8.0 * (f - 30.0) / 150.0 / 20.0)
            val fade = minOf(1.0, t / 0.2, (sec - t) / 0.2)
            out[i] = lp.process((pulseAmp * body * rpmGain * fade + 0.03 * (rnd.nextDouble() * 2 - 1) * fade).toFloat())
        }
        return normalize(out, 0.7f)
    }

    /** 부드러운 저음 쿵(60Hz, 빠른 감쇠) + 약간의 잡음. */
    fun footstep(): FloatArray {
        val out = buf(0.2)
        val rnd = Random(4)
        val lp = Biquad.lowPass(sr, 800.0)
        for (i in out.indices) {
            val t = i.toDouble() / sr
            val attack = (t / 0.008).coerceAtMost(1.0)
            val body = sin(2 * PI * 60 * t) * exp(-t * 30)
            val scuff = lp.process(rnd.nextFloat() * 2 - 1) * exp(-t * 40)
            out[i] = (attack * (0.8 * body + 0.3 * scuff)).toFloat()
        }
        return normalize(out, 0.5f)
    }

    private fun mix(): FloatArray {
        val out = engine(4.0)
        for (i in out.indices) out[i] *= 0.5f
        add(out, punch(), 0.5)
        add(out, punch(), 0.9)
        add(out, gunshot(), 1.5)
        add(out, gunshot(), 1.8)
        add(out, explosion(), 2.3)
        return normalize(out, 0.9f)
    }

    private fun add(dst: FloatArray, src: FloatArray, atSec: Double) {
        val start = (atSec * sr).toInt()
        for (i in src.indices) {
            val j = start + i
            if (j >= dst.size) break
            dst[j] += src[i]
        }
    }

    private fun repeat(one: FloatArray, times: Int, gapSec: Double): FloatArray {
        val step = (gapSec * sr).toInt()
        val out = FloatArray(step * (times - 1) + one.size + sr / 10)
        for (k in 0 until times) {
            val start = k * step
            for (i in one.indices) out[start + i] += one[i]
        }
        return out
    }

    private fun normalize(x: FloatArray, peak: Float): FloatArray {
        var m = 0f
        for (v in x) { val a = if (v < 0) -v else v; if (a > m) m = a }
        if (m > 0f) { val g = peak / m; for (i in x.indices) x[i] *= g }
        return x
    }
}
