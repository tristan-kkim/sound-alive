package app.soundalive.core

import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * 음높이로 구분(0.4.4): 소리의 음높이를 진동이 되풀이되는 간격으로, 소리 크기를 진동 세기로 옮긴다.
 *
 * 관계(고정, 적응 없음):
 * - 음높이 위치 p = log2(f / 50Hz) / log2(1200Hz / 50Hz)  (0..1, 한 옥타브 ≈ 0.22)
 * - 펄스 간격 T = 250ms × (40/250)^p. 낮은음일수록 느리게, 높은음일수록 빠르게 되풀이한다.
 *   50Hz 이하 250ms(초당 4번) · 110Hz 158ms · 220Hz 106ms · 440Hz 71ms · 880Hz 48ms · 1200Hz 이상 40ms(초당 25번).
 *   한 옥타브 올라가면 간격이 약 0.67배.
 * - 소리 크기 L = 소리 크기 그대로(0.4.3)와 같은 dB 직선(-6dBFS 이상 1, 반응 범위 아래 0 = 멈춤).
 * - 강약(0.4.5) s = L². 0.4.4는 진폭만 L에 비례하고 펄스 길이는 고정이라, 세기 상한 70%에서 게임 소리(-25~-10dBFS)가
 *   진폭 120~160 사이에 몰리고 높은음의 16ms 펄스는 모터가 다 올라가기 전에 끝나 강약이 거의 느껴지지 않았다.
 *   이제 두 가지로 함께 낸다.
 *   - 진폭 = 세기 상한 × (0.15 + 0.85·s)
 *   - 펄스 길이 = 간격 × (0.12 + 0.63·s), 10ms 이상, 간격 - 8ms 이하, 120ms 이하
 *   -6/-16/-26/-36dBFS(220Hz, 상한 100%) → 진폭 254/165/98/56, 길이 80/52/32/19ms. 한 펄스의 진폭×길이는 약 19배 차이
 *   (0.4.4는 진폭만 255/194/134/73, 3.5배). 진폭 제어가 없는 모터는 진폭이 무시되고 길이만 남는다(80 → 19ms, 약 4배).
 * - 같은 크기면 음높이가 달라도 강약(s)은 같고 간격만 다르다. 같은 음높이면 크기가 달라도 간격은 같고 강약만 다르다.
 *
 * 소리 종류별 처리:
 * - 무음(반응 범위 아래): 새 펄스를 내지 않고, 울리는 중인 펄스가 있으면 바로 멈춘다. 다음 소리의 첫 펄스는 바로 낸다.
 * - 잡음(음높이가 뚜렷하지 않음, [PitchTracker.TONAL_MIN] 아래): 대역 에너지 무게중심(저음 위주 0 ~ 고음 위주 1)을
 *   음높이 위치 대신 쓴다. 저음 잡음(폭발·엔진)은 느리게, 쉭 하는 고음 잡음은 빠르게.
 * - 복합음: [PitchTracker]가 고른 가장 뚜렷한 공통 주기를 쓴다. 최근 세 번의 추정값 가운데값을 쓰고
 *   [SMOOTH_MS]로 부드럽게 따라가 화음·배음 사이를 오가며 간격이 흔들리지 않게 한다.
 *
 * 명령: 펄스가 시작하는 10ms 구간에서만 "쉼(구간 안 위치) + 펄스" 파형 하나를 보낸다. 사이에는 아무것도 보내지 않아
 * 앞 펄스를 끊지 않는다. 펄스 위상은 누적하므로 음높이가 바뀌어도 간격이 튀지 않는다.
 * 진폭 제어가 없는 모터는 세기 대신 켜짐/꺼짐만 나지만 간격(음높이)은 그대로 전달된다.
 */
class PitchPlanner(
    private val frameMs: Int = 10,
    settings: HapticSettings = HapticSettings(),
) {
    var settings: HapticSettings = settings.sanitized()
        set(value) { field = value.sanitized() }

    private var phase = 1f
    private var smoothed = -1f
    private val history = FloatArray(3)
    private var historyCount = 0
    private var pulseRemainingMs = 0
    private var silent = true

    /** 지금 펄스 간격(ms)과 음높이 위치(0..1). 화면 표시용 */
    var periodMs: Float = 0f
        private set
    var position: Float = 0f
        private set

    data class Out(val frame: HapticFrame, val command: VibrationCommand?)

    fun process(f: FrameFeatures): Out {
        val s = settings
        val cap = s.intensity.coerceIn(0f, 1f)
        val loud = loudnessTarget(f.levelDb, s)
        pulseRemainingMs = (pulseRemainingMs - frameMs).coerceAtLeast(0)
        if (loud <= 0f || cap <= 0f) {
            val cmd = if (pulseRemainingMs > 0) VibrationCommand.Stop else null
            pulseRemainingMs = 0
            silent = true; phase = 1f; historyCount = 0; smoothed = -1f; periodMs = 0f
            return Out(HapticFrame(0f, 0f, false, 0f, pan = f.pan), cmd)
        }
        val raw = if (f.f0Hz > 0f && f.tonality >= PitchTracker.TONAL_MIN) position(f.f0Hz) else f.pitch.coerceIn(0f, 1f)
        val p = smoothPosition(raw)
        position = p
        val period = periodFor(p)
        periodMs = period
        val amplitude = amplitudeOf(strengthOf(loud), cap)
        val hf = HapticFrame(amplitude, 0f, false, 0f, pitch = p, pan = f.pan)

        // 이 구간(frameMs) 안에서 펄스가 시작하는지 본다. 소리가 막 시작하면 바로 첫 펄스.
        val untilOnset = if (silent) 0f else (1f - phase) * period
        silent = false
        if (untilOnset >= frameMs) {
            phase += frameMs / period
            return Out(hf, null)
        }
        val delay = untilOnset.roundToInt().coerceIn(0, frameMs - 1)
        phase = ((frameMs - untilOnset) / period).coerceIn(0f, 1f)
        val strength = strengthOf(loud)
        val on = pulseLengthMs(period, strength)
        val amp = DirectPlanner.toAmp(amplitudeOf(strength, cap))
        val pan = if (s.spatial) f.pan.coerceIn(-1f, 1f) else 0f
        val cmd = if (delay > 0) VibrationCommand.Waveform(longArrayOf(delay.toLong(), on.toLong()), intArrayOf(0, amp), pan)
        else VibrationCommand.Waveform(longArrayOf(on.toLong()), intArrayOf(amp), pan)
        pulseRemainingMs = delay + on
        return Out(hf, cmd)
    }

    private fun smoothPosition(raw: Float): Float {
        history[historyCount % 3] = raw
        historyCount++
        val med = if (historyCount < 3) raw else {
            val a = history[0]; val b = history[1]; val c = history[2]
            maxOf(minOf(a, b), minOf(maxOf(a, b), c))
        }
        smoothed = if (smoothed < 0f) med else smoothed + (med - smoothed) * (1f - exp(-frameMs / SMOOTH_MS))
        return smoothed
    }

    fun reset() {
        phase = 1f; smoothed = -1f; historyCount = 0; pulseRemainingMs = 0; silent = true; periodMs = 0f; position = 0f
    }

    companion object {
        const val LOW_HZ = 50.0
        const val HIGH_HZ = 1200.0
        const val PERIOD_LOW_MS = 250f
        const val PERIOD_HIGH_MS = 40f
        const val SMOOTH_MS = 40f

        /** 주파수 → 음높이 위치 0..1(로그, 50Hz = 0, 1200Hz = 1) */
        fun position(hz: Float): Float =
            if (hz <= 0f) 0f else (ln(hz / LOW_HZ) / ln(HIGH_HZ / LOW_HZ)).toFloat().coerceIn(0f, 1f)

        /** 음높이 위치 → 펄스 간격(ms) */
        fun periodFor(p: Float): Float = PERIOD_LOW_MS * (PERIOD_HIGH_MS / PERIOD_LOW_MS).pow(p.coerceIn(0f, 1f))

        const val AMP_FLOOR = 0.15f
        const val DUTY_MIN = 0.12f
        const val DUTY_MAX = 0.75f
        const val PULSE_MIN_MS = 10
        const val PULSE_MAX_MS = 120
        const val GAP_MIN_MS = 8

        /** 소리 크기(0..1) → 강약(0..1). 제곱으로 벌려 작은 소리와 큰 소리의 차이를 키운다 */
        fun strengthOf(loud: Float): Float = loud.coerceIn(0f, 1f).let { it * it }

        /** 강약 → 진폭(0..1). 세기 상한을 넘지 않는다. 강약 0이면 0 */
        fun amplitudeOf(strength: Float, cap: Float): Float =
            if (strength <= 0f) 0f else (AMP_FLOOR + (1f - AMP_FLOOR) * strength.coerceIn(0f, 1f)) * cap.coerceIn(0f, 1f)

        /** 간격·강약 → 펄스 길이(ms). 다음 펄스와 [GAP_MIN_MS] 이상 떨어지게 */
        fun pulseLengthMs(period: Float, strength: Float): Int {
            val raw = period * (DUTY_MIN + (DUTY_MAX - DUTY_MIN) * strength.coerceIn(0f, 1f))
            val max = minOf(PULSE_MAX_MS, (period - GAP_MIN_MS).roundToInt()).coerceAtLeast(PULSE_MIN_MS)
            return raw.roundToInt().coerceIn(PULSE_MIN_MS, max)
        }

        /** 0.4.4의 펄스 길이(간격의 40%, 15~50ms). 진단 화면의 비교용 */
        fun pulseLengthMs044(period: Float): Int = (period * 0.4f).roundToInt().coerceIn(15, 50)

        /** 시험용: 같은 간격으로 [ms] 동안 펄스를 되풀이하는 파형(쉼, 펄스, 쉼 ...). 진폭은 0..255 */
        fun pulseTrain(period: Float, onMs: Int, amp: Int, ms: Long): VibrationCommand.Waveform {
            val t = ArrayList<Long>(); val a = ArrayList<Int>()
            var at = 0L
            val p = period.roundToInt().toLong()
            while (at + onMs <= ms) {
                t += onMs.toLong(); a += amp.coerceIn(1, 255)
                t += (p - onMs).coerceAtLeast(1); a += 0
                at += p
            }
            return VibrationCommand.Waveform(t.toLongArray(), a.toIntArray())
        }

        /** 소리 크기 그대로와 같은 dB 직선 */
        fun loudnessTarget(db: Float, s: HapticSettings): Float {
            val floor = s.directCeilDb - s.directRangeDb
            if (db <= floor) return 0f
            return ((db - floor) / s.directRangeDb).coerceIn(0f, 1f)
        }
    }
}
