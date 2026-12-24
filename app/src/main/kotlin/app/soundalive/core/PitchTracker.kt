package app.soundalive.core

import kotlin.math.ceil
import kotlin.math.max

/**
 * 음높이(기본 주파수) 추정(0.4.4). YIN(de Cheveigné & Kawahara 2002)의 차이 함수 + 누적 평균 정규화.
 *
 * - 입력을 약 11~12kHz로 줄여(저역 통과 후 [decimation]개마다 하나) 계산량을 줄인다. 48kHz → 12kHz, 44.1kHz → 11.025kHz.
 * - 최근 [WINDOW_MS] + 가장 낮은 음 한 주기(20ms) 분량을 들고 있다가 [analyze]마다 다시 계산한다.
 * - 찾는 범위 [MIN_HZ]~[MAX_HZ]. 이 밖의 음은 가장 가까운 끝으로 본다(진동 쪽에서 포화).
 * - [tonality]: 1 - (가장 잘 맞는 주기의 정규화 차이). 순음·악기음은 0.9 이상, 잡음은 0.5 아래.
 *   [TONAL_MIN] 아래면 음높이가 없는 소리(잡음)로 보고 [hz] = 0.
 * - 여러 음이 섞이면 함께 반복되는 가장 뚜렷한 주기를 고른다. 배음이 있는 한 음은 기본음(기본음이 약해도),
 *   화음은 공통 주기(대개 가장 낮은 음이나 그 아래 근음), 잡음 위의 음은 음이 잡음보다 뚜렷할 때만.
 *
 * 소리는 이 객체 안의 고정 크기 버퍼에만 잠깐 머물고 저장되지 않는다.
 */
class PitchTracker(sampleRate: Int) {
    val decimation: Int = max(1, sampleRate / 11_000)
    val rate: Double = sampleRate.toDouble() / decimation
    private val maxLag = ceil(rate / MIN_HZ).toInt()
    private val minLag = max(2, (rate / MAX_HZ).toInt())
    private val window = (rate * WINDOW_MS / 1000).toInt()
    private val size = window + maxLag + 1
    private val buf = FloatArray(size)
    private var write = 0
    private var filled = 0
    private var phase = 0
    private val aa1 = Biquad.lowPass(sampleRate, minOf(3000.0, rate * 0.4))
    private val aa2 = Biquad.lowPass(sampleRate, minOf(3000.0, rate * 0.4))
    private val diff = FloatArray(maxLag + 1)
    private val lin = FloatArray(size)

    /** 마지막 [analyze] 결과. 음높이가 없으면 0 */
    var hz: Float = 0f
        private set
    var tonality: Float = 0f
        private set

    fun push(x: Float) {
        val y = aa2.process(aa1.process(x))
        if (++phase < decimation) return
        phase = 0
        buf[write] = y
        write = (write + 1) % size
        if (filled < size) filled++
    }

    fun analyze() {
        if (filled < size) { hz = 0f; tonality = 0f; return }
        // 고리 버퍼를 시간 순서로 편다
        for (i in 0 until size) lin[i] = buf[(write + i) % size]
        var energy = 0.0
        for (j in 0 until window) energy += lin[j] * lin[j]
        if (energy / window < SILENT_POWER) { hz = 0f; tonality = 0f; return }

        // 차이 함수 d(τ) = Σ (x_j - x_{j+τ})², 누적 평균 정규화 d'(τ) = d(τ)·τ / Σ_{k≤τ} d(k)
        diff[0] = 1f
        var running = 0.0
        for (tau in 1..maxLag) {
            var s = 0.0
            for (j in 0 until window) { val d = lin[j] - lin[j + tau]; s += d * d }
            running += s
            diff[tau] = if (running > 0) (s * tau / running).toFloat() else 1f
        }
        // 문턱 아래로 처음 내려간 곳의 바닥(가장 짧은 주기). 없으면 전체 최솟값.
        var best = -1
        var tau = minLag
        while (tau <= maxLag) {
            if (diff[tau] < ABS_THRESHOLD) {
                while (tau + 1 <= maxLag && diff[tau + 1] < diff[tau]) tau++
                best = tau; break
            }
            tau++
        }
        if (best < 0) {
            best = minLag
            for (t in minLag..maxLag) if (diff[t] < diff[best]) best = t
        }
        val dmin = diff[best]
        tonality = (1f - dmin).coerceIn(0f, 1f)
        if (tonality < TONAL_MIN) { hz = 0f; return }
        // 포물선 보간으로 주기를 1표본보다 곱게
        var period = best.toDouble()
        if (best in (minLag + 1) until maxLag) {
            val a = diff[best - 1]; val b = diff[best]; val c = diff[best + 1]
            val den = a - 2 * b + c
            if (den > 1e-9f) period += (0.5 * (a - c) / den).coerceIn(-0.5, 0.5)
        }
        hz = (rate / period).toFloat()
    }

    fun reset() {
        buf.fill(0f); write = 0; filled = 0; phase = 0; aa1.reset(); aa2.reset(); hz = 0f; tonality = 0f
    }

    companion object {
        const val MIN_HZ = 50.0
        const val MAX_HZ = 1200.0
        const val WINDOW_MS = 25
        const val ABS_THRESHOLD = 0.15f
        const val TONAL_MIN = 0.6f
        /** 약 -70dBFS 아래 RMS는 무음으로 본다 */
        const val SILENT_POWER = 1e-7
    }
}
