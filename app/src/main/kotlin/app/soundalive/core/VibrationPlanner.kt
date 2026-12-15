package app.soundalive.core

import kotlin.math.roundToInt

/** 기기에 맞춰 고르는 진동 방식. */
enum class HapticMode {
    /** 세기(진폭) 제어가 되는 기기: 짧은 waveform을 이어 붙인다. 음높이는 펄스 간격(질감)으로 나타낸다. */
    AMPLITUDE,

    /** 세기 제어가 안 되는 기기: 타격 순간에만 길이가 다른 짧은 진동을 낸다(세기는 길이로 표현). */
    ON_OFF,

    /** 엔벨로프 효과가 되는 기기(Android 16+): 타격은 세기·날카로움 엔벨로프로, 나머지는 AMPLITUDE와 같다. */
    ENVELOPE,

    /**
     * 주파수 제어가 되는 기기(Android 16+, 주파수 프로필 있음): 이어지는 진동도 음높이에 맞춘 주파수로 낸다.
     * 타격은 ENVELOPE와 같다.
     */
    FREQUENCY,

    /** 대역 분담(세기 제어 모터 + primitive): 저음은 세기 파형, 충격과 중·고음은 primitive. [BandPlanner] */
    BANDS,

    /** 소리 크기 그대로(0.4.3): 전 대역 dB를 적응 없이 세기로. [DirectPlanner] */
    DIRECT,

    /** 음높이로 구분(0.4.4): 음높이 → 펄스 간격, 크기 → 세기. [PitchPlanner] */
    PITCH,
}

data class EnvelopePoint(val intensity: Float, val sharpness: Float, val durationMs: Long)

/** pitch(0..1)는 출력 쪽에서 기기의 쓸 만한 주파수 범위로 옮긴다. */
data class FrequencyPoint(val amplitude: Float, val pitch: Float, val durationMs: Long)

/** 안드로이드 Vibrator로 옮기기 직전의 명령. 안드로이드 타입에 의존하지 않아 JVM에서 시험할 수 있다. */
sealed class VibrationCommand {
    /**
     * amplitudes는 0..255, timingsMs와 길이가 같다.
     * [pan]은 모터가 둘 이상일 때 좌우로 나누는 데 쓴다(-1 왼쪽 ~ +1 오른쪽).
     */
    class Waveform(val timingsMs: LongArray, val amplitudes: IntArray, val pan: Float = 0f) : VibrationCommand() {
        val totalMs: Long get() = timingsMs.sum()
        override fun toString() = "Waveform(${timingsMs.toList()}, ${amplitudes.toList()}, pan=$pan)"
    }

    data class Pulse(val durationMs: Long) : VibrationCommand()

    /** 마지막 점의 intensity는 항상 0이다(BasicEnvelopeBuilder 요구 사항). */
    data class Envelope(val points: List<EnvelopePoint>) : VibrationCommand()

    /** WaveformEnvelopeBuilder로 낸다. 마지막 점은 다음 명령을 기다리는 유지 구간이다. */
    data class Frequency(val points: List<FrequencyPoint>) : VibrationCommand()

    /** Composition primitive 하나. scale은 0..세기 상한. [band]: 0 저음, 1 중음, 2 고음 */
    data class Primitive(val kind: PrimitiveKind, val scale: Float, val band: Int) : VibrationCommand()

    /**
     * primitive 여러 개를 이어서(0.4.2 세기 표현: 횟수·종류). [Part.delayMs]는 앞 primitive가 끝난 뒤 쉬는 시간.
     * scale은 0..세기 상한.
     */
    data class Composition(val parts: List<Part>) : VibrationCommand() {
        data class Part(val kind: PrimitiveKind, val scale: Float, val delayMs: Int)
    }

    data object Stop : VibrationCommand()
}

/**
 * [HapticFrame]을 받아 몇 구간씩 묶어 [VibrationCommand]로 만든다.
 *
 * 구간마다 vibrate()를 부르면 시스템 호출이 너무 잦으므로 [chunkFrames]개씩 묶는다.
 * 타격이 들어오면 묶음이 다 차기를 기다리지 않고 바로 내보내 지연을 줄인다.
 * 각 묶음의 끝에는 [holdMs]만큼 유지 구간을 붙여, 다음 명령이 조금 늦어도 끊기지 않게 한다
 * (다음 vibrate() 호출이 이전 진동을 대체한다).
 *
 * 음높이: 낮은 소리는 매끈하게, 중간은 10ms마다 세기가 출렁이게, 높은 소리는 5ms 간격으로 잘게 떨게 한다.
 * 방향: 한쪽으로 치우친 타격은 왼쪽 "강-약", 오른쪽 "약-강" 두 번 치기로 낸다(모터가 하나여도 구분되도록).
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
    private var frameCounter = 0L

    fun process(frame: HapticFrame): VibrationCommand? {
        frameCounter++
        return when (mode) {
            HapticMode.ON_OFF -> onOff(frame)
            else -> continuous(frame)
        }
    }

    fun reset() {
        buffer.clear()
        active = false
        suppressFrames = 0
        refractoryFrames = 0
        frameCounter = 0
    }

    private fun onOff(frame: HapticFrame): VibrationCommand? {
        if (refractoryFrames > 0) {
            refractoryFrames--
            return null
        }
        if (!frame.hit || frame.hitStrength <= 0f) return null
        // 세기를 바꿀 수 없으니 길이로 표현한다: 12ms(약) ~ 50ms(강).
        val ms = (MIN_PULSE_MS + (MAX_PULSE_MS - MIN_PULSE_MS) * frame.hitStrength).roundToInt().toLong()
        if (HapticMapper.isSide(frame.pan)) {
            val short = MIN_PULSE_MS.toLong()
            val amp = toAmp(frame.hitStrength)
            val timings = if (frame.pan < 0) longArrayOf(ms, SIDE_GAP_MS, short) else longArrayOf(short, SIDE_GAP_MS, ms)
            refractoryFrames = ((timings.sum() + REFRACTORY_EXTRA_MS) / frameMs).toInt()
            return VibrationCommand.Waveform(timings, intArrayOf(amp, 0, amp), frame.pan)
        }
        refractoryFrames = ((ms + REFRACTORY_EXTRA_MS) / frameMs).toInt()
        return VibrationCommand.Pulse(ms)
    }

    private fun continuous(frame: HapticFrame): VibrationCommand? {
        if (frame.hit && frame.hitStrength > 0f) {
            hitCommand(frame)?.let { return it }
        }
        if (suppressFrames > 0) {
            suppressFrames--
            // 타격 패턴이 울리는 동안에는 이어지는 진동으로 덮어쓰지 않는다.
            return null
        }
        buffer.add(frame)
        if (buffer.size < chunkFrames && !frame.hit) return null
        val frames = buffer.toList()
        buffer.clear()
        if (frames.all { toAmp(it.amplitude) == 0 }) {
            return if (active) {
                active = false
                VibrationCommand.Stop
            } else null
        }
        active = true
        return if (mode == HapticMode.FREQUENCY) frequencyChunk(frames) else amplitudeChunk(frames)
    }

    private fun hitCommand(frame: HapticFrame): VibrationCommand? {
        val s = frame.hitStrength
        val side = HapticMapper.isSide(frame.pan)
        val usesEnvelope = mode == HapticMode.ENVELOPE || mode == HapticMode.FREQUENCY
        val a = minControlPointMs.coerceAtLeast(1)
        val cmd: VibrationCommand = when {
            usesEnvelope && side -> {
                val first = if (frame.pan < 0) s else s * SIDE_WEAK
                val second = if (frame.pan < 0) s * SIDE_WEAK else s
                VibrationCommand.Envelope(listOf(
                    EnvelopePoint(first, frame.sharpness, a),
                    EnvelopePoint(0f, frame.sharpness, maxOf(a, SIDE_GAP_MS)),
                    EnvelopePoint(second, frame.sharpness, a),
                    EnvelopePoint(0f, frame.sharpness, maxOf(a, 30)),
                ))
            }
            usesEnvelope -> VibrationCommand.Envelope(listOf(
                EnvelopePoint(s, frame.sharpness, a),
                EnvelopePoint(s * 0.5f, frame.sharpness, maxOf(a, 40)),
                EnvelopePoint(0f, frame.sharpness, maxOf(a, 60)),
            ))
            side -> {
                val strong = toAmp(s)
                val weak = toAmp(s * SIDE_WEAK)
                if (frame.pan < 0) VibrationCommand.Waveform(longArrayOf(18, SIDE_GAP_MS, 12), intArrayOf(strong, 0, weak), frame.pan)
                else VibrationCommand.Waveform(longArrayOf(12, SIDE_GAP_MS, 18), intArrayOf(weak, 0, strong), frame.pan)
            }
            else -> return null // 가운데 타격은 이어지는 진동 묶음을 바로 내보내는 것으로 충분하다
        }
        buffer.clear()
        val total = when (cmd) {
            is VibrationCommand.Envelope -> cmd.points.sumOf { it.durationMs }
            is VibrationCommand.Waveform -> cmd.totalMs
            else -> 0L
        }
        suppressFrames = (total / frameMs * 2 / 3).toInt()
        active = true
        return cmd
    }

    private fun amplitudeChunk(frames: List<HapticFrame>): VibrationCommand.Waveform {
        val timings = ArrayList<Long>(frames.size * 2 + 1)
        val amps = ArrayList<Int>(frames.size * 2 + 1)
        val startIndex = frameCounter - frames.size
        frames.forEachIndexed { i, f ->
            val a = f.amplitude
            when (textureOf(f.pitch)) {
                Texture.SMOOTH -> { timings += frameMs.toLong(); amps += toAmp(a) }
                Texture.ROUGH -> {
                    // 10ms마다 세게/약하게 번갈아(약 50Hz 출렁임)
                    val strong = (startIndex + i) % 2 == 0L
                    timings += frameMs.toLong(); amps += toAmp(if (strong) a else a * 0.45f)
                }
                Texture.BUZZ -> {
                    // 5ms마다 세게/거의 끔(약 100Hz 떨림)
                    val half = (frameMs / 2).toLong()
                    timings += half; amps += toAmp(a)
                    timings += frameMs - half; amps += toAmp(a * 0.2f)
                }
            }
        }
        val last = frames.last()
        timings += holdMs
        amps += toAmp(if (textureOf(last.pitch) == Texture.SMOOTH) last.amplitude else last.amplitude * 0.7f)
        val pan = frames.map { it.pan }.average().toFloat()
        return VibrationCommand.Waveform(timings.toLongArray(), amps.toIntArray(), pan)
    }

    private fun frequencyChunk(frames: List<HapticFrame>): VibrationCommand.Frequency {
        val pts = frames.map { FrequencyPoint(it.amplitude.coerceIn(0f, 1f), it.pitch.coerceIn(0f, 1f), frameMs.toLong()) }
        val last = pts.last()
        return VibrationCommand.Frequency(pts + FrequencyPoint(last.amplitude, last.pitch, holdMs))
    }

    enum class Texture { SMOOTH, ROUGH, BUZZ }

    companion object {
        const val MIN_PULSE_MS = 12f
        const val MAX_PULSE_MS = 50f
        const val REFRACTORY_EXTRA_MS = 40L
        const val SIDE_GAP_MS = 35L
        const val SIDE_WEAK = 0.45f

        /** 이보다 약한 진폭은 손으로 거의 느끼지 못하고 모터만 떨게 하므로 0으로 둔다. */
        const val MIN_AMPLITUDE = 6

        fun textureOf(pitch: Float) = when {
            pitch < 0.35f -> Texture.SMOOTH
            pitch < 0.7f -> Texture.ROUGH
            else -> Texture.BUZZ
        }

        /** 0..1 진폭을 VibrationEffect 진폭(1..255)으로. 255(정상 최대)를 절대 넘지 않는다. */
        fun toAmp(a: Float): Int {
            val v = (a.coerceIn(0f, 1f) * 255f).roundToInt()
            return if (v < MIN_AMPLITUDE) 0 else v.coerceAtMost(255)
        }
    }
}
