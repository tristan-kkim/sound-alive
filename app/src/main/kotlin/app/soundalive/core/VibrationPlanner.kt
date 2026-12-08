package app.soundalive.core

import kotlin.math.roundToInt

/** 기기에 맞춰 고르는 진동 방식. */
enum class HapticMode {
    /** 세기(진폭) 제어가 되는 기기: 짧은 waveform을 이어 붙인다. */
    AMPLITUDE,

    /** 세기 제어가 안 되는 기기: 타격 순간에만 길이가 다른 짧은 진동을 낸다(세기는 길이로 표현). */
    ON_OFF,

    /** 엔벨로프 효과가 되는 기기(Android 16+): 타격은 세기·날카로움 엔벨로프로, 나머지는 AMPLITUDE와 같다. */
    ENVELOPE,
}

data class EnvelopePoint(val intensity: Float, val sharpness: Float, val durationMs: Long)

/** 안드로이드 Vibrator로 옮기기 직전의 명령. 안드로이드 타입에 의존하지 않아 JVM에서 시험할 수 있다. */
sealed class VibrationCommand {
    /** amplitudes는 0..255. timingsMs와 길이가 같다. */
    class Waveform(val timingsMs: LongArray, val amplitudes: IntArray) : VibrationCommand() {
        val totalMs: Long get() = timingsMs.sum()
        override fun toString() = "Waveform(${timingsMs.toList()}, ${amplitudes.toList()})"
    }

    data class Pulse(val durationMs: Long) : VibrationCommand()

    /** 마지막 점의 intensity는 항상 0이다(BasicEnvelopeBuilder 요구 사항). */
    data class Envelope(val points: List<EnvelopePoint>) : VibrationCommand()

    data object Stop : VibrationCommand()
}

/**
 * [HapticFrame]을 받아 몇 구간씩 묶어 [VibrationCommand]로 만든다.
 *
 * 구간마다 vibrate()를 부르면 시스템 호출이 너무 잦으므로 [chunkFrames]개씩 묶는다.
 * 타격이 들어오면 묶음이 다 차기를 기다리지 않고 바로 내보내 지연을 줄인다.
 * 각 waveform의 마지막 값은 [holdMs]만큼 더 길게 잡아, 다음 명령이 조금 늦어도 끊기지 않게 한다
 * (다음 vibrate() 호출이 이전 진동을 대체한다).
 */
class VibrationPlanner(
    val mode: HapticMode,
    private val frameMs: Int = 10,
    val chunkFrames: Int = 3,
    private val holdMs: Long = 30,
    /** 엔벨로프 제어점 사이 최소 시간(기기가 알려 준 값). */
    private val minControlPointMs: Long = 10,
) {
    private val buffer = ArrayList<HapticFrame>(chunkFrames)
    private var active = false
    private var suppressFrames = 0
    private var refractoryFrames = 0

    fun process(frame: HapticFrame): VibrationCommand? = when (mode) {
        HapticMode.ON_OFF -> onOff(frame)
        HapticMode.AMPLITUDE -> amplitude(frame, allowEnvelopeHits = false)
        HapticMode.ENVELOPE -> amplitude(frame, allowEnvelopeHits = true)
    }

    fun reset() {
        buffer.clear()
        active = false
        suppressFrames = 0
        refractoryFrames = 0
    }

    private fun onOff(frame: HapticFrame): VibrationCommand? {
        if (refractoryFrames > 0) {
            refractoryFrames--
            return null
        }
        if (!frame.hit || frame.hitStrength <= 0f) return null
        // 세기를 바꿀 수 없으니 길이로 표현한다: 12ms(약) ~ 50ms(강).
        val ms = (MIN_PULSE_MS + (MAX_PULSE_MS - MIN_PULSE_MS) * frame.hitStrength).roundToInt().toLong()
        refractoryFrames = ((ms + REFRACTORY_EXTRA_MS) / frameMs).toInt()
        return VibrationCommand.Pulse(ms)
    }

    private fun amplitude(frame: HapticFrame, allowEnvelopeHits: Boolean): VibrationCommand? {
        if (allowEnvelopeHits && frame.hit && frame.hitStrength > 0f) {
            buffer.clear()
            val s = frame.hitStrength
            val a = minControlPointMs.coerceAtLeast(1)
            val points = listOf(
                EnvelopePoint(s, frame.sharpness, a),
                EnvelopePoint(s * 0.5f, frame.sharpness, maxOf(a, 40)),
                EnvelopePoint(0f, frame.sharpness, maxOf(a, 60)),
            )
            suppressFrames = (points.sumOf { it.durationMs } / frameMs / 2).toInt()
            active = true
            return VibrationCommand.Envelope(points)
        }
        if (suppressFrames > 0) {
            suppressFrames--
            // 엔벨로프 타격이 울리는 동안에는 이어지는 waveform으로 덮어쓰지 않는다.
            return null
        }
        buffer.add(frame)
        if (buffer.size < chunkFrames && !frame.hit) return null
        val amps = IntArray(buffer.size) { toAmp(buffer[it].amplitude) }
        buffer.clear()
        if (amps.all { it == 0 }) {
            return if (active) {
                active = false
                VibrationCommand.Stop
            } else null
        }
        active = true
        val timings = LongArray(amps.size) { frameMs.toLong() }
        timings[timings.lastIndex] += holdMs
        return VibrationCommand.Waveform(timings, amps)
    }

    companion object {
        const val MIN_PULSE_MS = 12f
        const val MAX_PULSE_MS = 50f
        const val REFRACTORY_EXTRA_MS = 40L

        /** 이보다 약한 진폭은 손으로 거의 느끼지 못하고 모터만 떨게 하므로 0으로 둔다. */
        const val MIN_AMPLITUDE = 6

        /** 0..1 진폭을 VibrationEffect 진폭(1..255)으로. 255(정상 최대)를 절대 넘지 않는다. */
        fun toAmp(a: Float): Int {
            val v = (a.coerceIn(0f, 1f) * 255f).roundToInt()
            return if (v < MIN_AMPLITUDE) 0 else v.coerceAtMost(255)
        }
    }
}
