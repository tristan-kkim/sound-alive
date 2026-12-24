package app.soundalive.core

import kotlin.math.exp
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * 소리 크기 그대로(0.4.3): 캡처한 소리의 실제 크기(dBFS, 감도 포함)를 진동 세기로 바로 옮긴다.
 *
 * 0.4.2까지의 대역 분담이 일률적으로 느껴진 원인(docs/원인_분석.md 0.4.3 절):
 * - 세기를 "최근 최대 크기"에 대한 상대값으로 정했다. 최대가 천천히 따라오므로 같은 소리를 작게 틀어도 몇 초 뒤엔 같은 세기가 된다.
 * - 효과음 위주의 배경 거르기가 이어지는 소리를 0.5초쯤 뒤 지운다. 크레셴도·이어지는 음악은 세기에 남지 않는다.
 * - 이어지는 진동은 저음 대역만 따라갔고, 중·고음은 크기와 상관없이 비슷한 primitive였다.
 *
 * 여기서는 적응·정규화를 하지 않는다. 전 대역 RMS dB를 고정된 범위에 1:1로 놓는다.
 * - [HapticSettings.directCeilDb] 이상 = 세기 상한, 그보다 [HapticSettings.directRangeDb] 아래 = 0(멈춤).
 *   그 사이는 dB에 비례(10dB 작아지면 범위 42dB 기준 상한의 24%만큼 약해진다).
 * - 올라갈 때는 바로, 내려갈 때는 [HapticSettings.directReleaseMs]로 빠르게 줄인다. 무음 문턱 아래로 떨어지면 바로 0.
 * - 무음 구간이 오면 그 묶음 끝(최대 30ms)에서 바로 멈춤(cancel)을 보낸다. 잔진동을 남기지 않는다.
 * - 진폭은 세기 상한(정상 최대 255 이하)을 넘지 않는다.
 * - 좌우: 프레임의 pan을 명령에 실어, 모터가 둘이면 출력 쪽에서 나눈다.
 */
class DirectPlanner(
    private val frameMs: Int = 10,
    private val chunkFrames: Int = 3,
    settings: HapticSettings = HapticSettings(),
) {
    var settings: HapticSettings = settings.sanitized()
        set(value) { field = value.sanitized() }

    private var level = 0f
    private val chunk = ArrayList<Float>(chunkFrames)
    private var panSum = 0f
    private var active = false
    private var lastSentAmp = -1
    private var lastSentFrame = -1000L
    private var frame = 0L

    data class Out(val frame: HapticFrame, val command: VibrationCommand?)

    /** 크기(dBFS) → 0..1. 무음 문턱 아래는 0 */
    fun target(db: Float): Float {
        val s = settings
        val floor = s.directCeilDb - s.directRangeDb
        if (db <= floor) return 0f
        return ((db - floor) / s.directRangeDb).coerceIn(0f, 1f)
    }

    fun process(f: FrameFeatures): Out {
        frame++
        val s = settings
        val cap = s.intensity.coerceIn(0f, 1f)
        val t = target(f.levelDb)
        val k = exp(-frameMs / s.directReleaseMs)
        // 무음(문턱 아래)이면 바로 0: 소리가 멎은 뒤 진동이 남지 않게. 소리가 줄기만 할 때는 빠르게 따라 내려간다.
        level = when {
            t <= 0f -> 0f
            t >= level -> t
            else -> max(t, level * k)
        }
        if (level < RESIDUAL) level = t
        val amplitude = level * cap
        val hf = HapticFrame(amplitude, 0f, false, 0f, pan = f.pan)
        if (cap <= 0f) {
            chunk.clear()
            val cmd = if (active) { active = false; lastSentAmp = -1; VibrationCommand.Stop } else null
            return Out(hf, cmd)
        }
        chunk.add(amplitude)
        panSum += f.pan
        if (chunk.size < chunkFrames) return Out(hf, null)

        val amps = IntArray(chunk.size) { toAmp(chunk[it]) }
        val pan = if (s.spatial) (panSum / chunk.size).coerceIn(-1f, 1f) else 0f
        chunk.clear(); panSum = 0f
        if (amps.all { it == 0 }) {
            val cmd = if (active) { active = false; lastSentAmp = -1; VibrationCommand.Stop } else null
            return Out(hf, cmd)
        }
        // 같은 세기가 이어지고 직전 명령이 아직 덮고 있으면 다시 보내지 않는다(모터를 다시 시작시키지 않게).
        val steady = lastSentAmp >= 0 && amps.all { kotlin.math.abs(it - lastSentAmp) <= STEADY_TOLERANCE }
        val covered = (frame - lastSentFrame) * frameMs < chunkFrames * frameMs + HOLD_MS - frameMs
        if (steady && covered) return Out(hf, null)

        val timings = LongArray(amps.size + 1) { if (it < amps.size) frameMs.toLong() else HOLD_MS }
        active = true
        lastSentAmp = amps.last()
        lastSentFrame = frame
        return Out(hf, VibrationCommand.Waveform(timings, amps + amps.last(), pan))
    }

    fun reset() {
        level = 0f; chunk.clear(); panSum = 0f; active = false; lastSentAmp = -1; lastSentFrame = -1000L; frame = 0L
    }

    companion object {
        /** 이보다 작은 잔여 세기는 0으로(꼬리 끊기) */
        const val RESIDUAL = 0.02f
        const val HOLD_MS = 30L
        const val STEADY_TOLERANCE = 3

        /** 0..1 → 1..255. 아주 작은 값도 0이 되지 않게 1로 올린다(무음 판단은 0인지로만) */
        fun toAmp(a: Float): Int = if (a <= 0f) 0 else (a * 255f).roundToInt().coerceIn(1, 255)
    }
}
