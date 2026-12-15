package app.soundalive.core

import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/**
 * 세기를 무엇으로 나타낼지(0.4.2).
 *
 * 모터가 진폭 차이를 손에 느껴질 만큼 내지 못하는 기기가 있다(0.4.1 실기기 확인: 약·중·강이 구분되지 않음).
 * 그런 기기에서는 진폭 대신 시간 축(길이, 펄스 수·밀도)이나 primitive 종류로 세기를 나타낸다.
 * 진단 화면의 체감 시험 패턴과 변환 설정이 같은 이름·같은 계산을 쓴다.
 */
enum class StrengthAxis(val label: String, val description: String) {
    AMPLITUDE("진폭", "세기를 진동 세기(진폭)로. 0.4.1까지와 같다."),
    LENGTH("길이", "강할수록 길게. 타격은 10→120ms, 이어지는 진동은 60ms마다 켜진 시간 비율로."),
    DENSITY("펄스 수·밀도", "강할수록 촘촘하게. 타격은 1·2·3번 치기, 이어지는 진동은 짧은 펄스 간격 150→30ms."),
    KIND("primitive 종류", "약하면 TICK, 중간 CLICK, 강하면 THUD. 이어지는 진동은 진폭 그대로."),
    MIXED("혼합", "종류 + 횟수 + 진폭을 함께. 이어지는 진동은 켜진 시간 비율 + 진폭."),
}

/**
 * 변환이 만든 [VibrationCommand]의 세기를 [axis]에 맞게 다시 나타낸다. 안드로이드에 의존하지 않는다.
 *
 * - 시간 축으로 바꾼 진동의 켜진 부분은 세기 상한([cap])의 진폭으로 낸다. 모터 정상 최대(255)를 넘지 않는다.
 * - 진폭이 반영되지 않는 기기에서는 세기 상한도 효과가 없으므로, 상한을 길이·켜진 비율에도 곱한다.
 * - 이어지는 진동의 펄스는 절대 시각 기준으로 자른다. vibrate()가 30~40ms마다 이전 진동을 대체해도
 *   펄스 위상이 이어져야 밀도가 뭉개지지 않는다.
 * - 길게 바꾼 타격이 나는 동안에는 세기 파형을 보내지 않는다(다음 vibrate()가 타격을 끊지 않게).
 */
class StrengthEncoder(var axis: StrengthAxis = StrengthAxis.AMPLITUDE) {
    /** 세기 상한 0..1 */
    var cap: Float = 0.7f
    /** 타격 뒤 쉬는 시간(ms). 길게 바꾼 타격 뒤에도 똑같이 쉰다 */
    var hitGapMs: Int = 30
    /** 기기가 알려 준 primitive 길이(없으면 기본값). 여러 번 치기가 끝나는 시각을 셀 때 쓴다 */
    var primitiveDurationsMs: Map<PrimitiveKind, Long> = emptyMap()

    private var busyUntilMs = Long.MIN_VALUE

    fun reset() { busyUntilMs = Long.MIN_VALUE }

    fun configure(s: HapticSettings) {
        axis = s.strengthAxis
        cap = s.intensity.coerceIn(0f, 1f)
        hitGapMs = s.hitGapMs.coerceIn(0, 200)
    }

    private val capAmp: Int get() = (cap.coerceIn(0f, 1f) * 255f).roundToInt().coerceIn(0, 255)

    /** [nowMs]: 명령이 나가는 시각(소리 기준, 10ms 단위). 결과가 null이면 보내지 않는다. */
    fun encode(cmd: VibrationCommand?, nowMs: Long): VibrationCommand? {
        if (cmd == null || axis == StrengthAxis.AMPLITUDE) return cmd
        return when (cmd) {
            is VibrationCommand.Primitive -> hit(cmd.kind, level(cmd.scale), cmd.band).also { busy(nowMs, it) }
            is VibrationCommand.Waveform -> if (nowMs < busyUntilMs) null else continuous(cmd, nowMs)
            // 대역 분담은 타격 뒤 첫 무음 묶음에서 멈춤을 보낸다. 길게·여러 번으로 바꾼 타격이 아직 나는 중이면 끊지 않는다
            VibrationCommand.Stop -> if (nowMs < busyUntilMs) null else cmd
            else -> cmd
        }
    }

    private fun level(scale: Float) = if (cap <= 0f) 0f else (scale / cap).coerceIn(0f, 1f)

    private fun busy(nowMs: Long, c: VibrationCommand?) {
        val ms = when (c) {
            is VibrationCommand.Waveform -> c.totalMs
            is VibrationCommand.Composition -> c.parts.sumOf { it.delayMs + (primitiveDurationsMs[it.kind] ?: it.kind.defaultDurationMs) }
            else -> 0L
        }
        busyUntilMs = nowMs + ms + hitGapMs
    }

    /** 타격 하나. [level] 0..1(세기 상한 기준) */
    fun hit(kind: PrimitiveKind, level: Float, band: Int = 0): VibrationCommand? {
        val lv = level.coerceIn(0f, 1f)
        if (lv <= 0f || cap <= 0f) return null
        return when (axis) {
            StrengthAxis.AMPLITUDE -> VibrationCommand.Primitive(kind, lv * cap, band)
            StrengthAxis.LENGTH -> {
                if (capAmp == 0) return null
                VibrationCommand.Waveform(longArrayOf(hitLengthMs(lv)), intArrayOf(capAmp))
            }
            StrengthAxis.DENSITY -> VibrationCommand.Composition(
                List(hitCount(lv)) { i -> VibrationCommand.Composition.Part(kind, cap, if (i == 0) 0 else REPEAT_GAP_MS) },
            )
            StrengthAxis.KIND -> VibrationCommand.Composition(listOf(VibrationCommand.Composition.Part(kindFor(lv), cap, 0)))
            StrengthAxis.MIXED -> {
                val k = kindFor(lv)
                val n = if (lv >= STRONG) 2 else 1
                val scale = (cap * (MIXED_MIN_SCALE + (1f - MIXED_MIN_SCALE) * lv)).coerceIn(0.01f, 1f)
                VibrationCommand.Composition(List(n) { i -> VibrationCommand.Composition.Part(k, scale, if (i == 0) 0 else REPEAT_GAP_MS) })
            }
        }
    }

    /** 10ms(0) → 120ms × 상한(강), 지수적으로. 약 30%·중 60%·강 100%가 21·44·120ms로 단계마다 2배 넘게 */
    fun hitLengthMs(level: Float): Long {
        val max = (HIT_MAX_MS * cap.coerceIn(0f, 1f)).coerceAtLeast(HIT_MIN_MS.toFloat())
        return (HIT_MIN_MS * (max / HIT_MIN_MS).pow(level.coerceIn(0f, 1f))).roundToLong()
    }

    fun hitCount(level: Float): Int = when {
        level >= STRONG -> 3
        level >= MEDIUM -> 2
        else -> 1
    }

    fun kindFor(level: Float): PrimitiveKind = when {
        level >= STRONG -> PrimitiveKind.THUD
        level >= MEDIUM -> PrimitiveKind.CLICK
        else -> PrimitiveKind.TICK
    }

    /** 이어지는 진동. 각 구간의 진폭을 세기 수준으로 보고, 절대 시각 기준 펄스로 다시 자른다 */
    private fun continuous(cmd: VibrationCommand.Waveform, nowMs: Long): VibrationCommand? {
        if (axis == StrengthAxis.KIND) return cmd
        if (capAmp == 0) return null
        val t = ArrayList<Long>()
        val a = ArrayList<Int>()
        fun push(ms: Long, amp: Int) {
            if (ms <= 0) return
            if (a.isNotEmpty() && a.last() == amp) t[t.size - 1] = t.last() + ms else { t.add(ms); a.add(amp) }
        }
        var at = nowMs
        for (i in cmd.timingsMs.indices) {
            val segMs = cmd.timingsMs[i]
            val amp = cmd.amplitudes[i]
            if (amp <= 0) { push(segMs, 0); at += segMs; continue }
            val lv = (amp / (cap * 255f)).coerceIn(0f, 1f)
            val (period, onMs) = pulseShape(lv)
            val onAmp = if (axis == StrengthAxis.MIXED) amp.coerceAtMost(capAmp) else capAmp
            var x = at
            val end = at + segMs
            while (x < end) {
                val phase = Math.floorMod(x, period)
                val next = if (phase < onMs) minOf(end, x - phase + onMs) else minOf(end, x - phase + period)
                push(next - x, if (phase < onMs) onAmp else 0)
                x = next
            }
            at = end
        }
        // 구간 전체가 꺼진 위상이면 보내지 않는다(이전 명령의 꼬리도 꺼진 부분이라 결과가 같다)
        if (a.none { it > 0 }) return null
        return VibrationCommand.Waveform(t.toLongArray(), a.toIntArray(), cmd.pan)
    }

    /** (주기, 켜진 시간) ms. 세기 상한도 켜진 비율에 곱한다 */
    fun pulseShape(level: Float): Pair<Long, Long> {
        val lv = level.coerceIn(0f, 1f)
        val c = cap.coerceIn(0f, 1f)
        return when (axis) {
            StrengthAxis.DENSITY -> {
                val period = (DENSE_SLOW_MS * (DENSE_FAST_MS / DENSE_SLOW_MS).pow(lv * c)).roundToLong()
                period to minOf(PULSE_ON_MS, period)
            }
            StrengthAxis.MIXED -> PWM_PERIOD_MS to ((PWM_PERIOD_MS * (0.35f + 0.65f * lv) * c).roundToLong()).coerceIn(PULSE_ON_MS, PWM_PERIOD_MS)
            else -> PWM_PERIOD_MS to ((PWM_PERIOD_MS * lv * c).roundToLong()).coerceIn(PWM_MIN_ON_MS, PWM_PERIOD_MS)
        }
    }

    companion object {
        const val MEDIUM = 0.45f
        const val STRONG = 0.8f
        const val HIT_MIN_MS = 10L
        const val HIT_MAX_MS = 120f
        const val REPEAT_GAP_MS = 60
        const val MIXED_MIN_SCALE = 0.4f
        const val PWM_PERIOD_MS = 60L
        const val PWM_MIN_ON_MS = 10L
        const val PULSE_ON_MS = 15L
        const val DENSE_SLOW_MS = 150f
        const val DENSE_FAST_MS = 30f
    }
}
