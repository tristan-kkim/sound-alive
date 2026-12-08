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
    FOOTSTEPS("발소리", "부드러운 저음 쿵이 일정한 간격으로 여섯 번"),
    MIX("섞어서", "엔진 위로 타격·총성·폭발이 차례로"),
    ;

    fun synthesize(sampleRate: Int = 48_000): FloatArray = TestSoundSynth(sampleRate).render(this)
}

class TestSoundSynth(private val sr: Int) {

    fun render(sound: TestSound): FloatArray = when (sound) {
        TestSound.EXPLOSION -> explosion()
        TestSound.PUNCH -> repeat(punch(), times = 4, gapSec = 0.45)
        TestSound.GUNSHOT -> repeat(gunshot(), times = 3, gapSec = 0.35)
        TestSound.ENGINE -> engine(2.5)
        TestSound.FOOTSTEPS -> repeat(footstep(), times = 6, gapSec = 0.42)
        TestSound.MIX -> mix()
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
