package app.soundalive.core

import kotlin.math.max
import kotlin.math.pow

/**
 * 변환 설정. 모든 값은 사용자가 바꿀 수 있다.
 *
 * [intensity]는 진동 세기의 상한(0..1)이다. 1이 모터의 정상 최대 세기(VibrationEffect 진폭 255)이고
 * 이보다 크게 만들 방법은 두지 않는다.
 */
data class HapticSettings(
    val intensity: Float = 0.7f,
    val bassWeight: Float = 1.0f,
    val transientWeight: Float = 1.0f,
    val loudnessWeight: Float = 0.35f,
    /** 이보다 작은 소리(정규화 크기)는 진동하지 않는다. */
    val gate: Float = 0.12f,
    /** 진동이 줄어드는 속도(ms). 짧을수록 또렷하고, 길수록 부드럽다. */
    val releaseMs: Float = 70f,
    /** 이 값 이상의 순간 충격은 "타격"으로 본다. */
    val hitThreshold: Float = 0.3f,
) {
    fun sanitized() = copy(
        intensity = intensity.coerceIn(0f, 1f),
        bassWeight = bassWeight.coerceIn(0f, 2f),
        transientWeight = transientWeight.coerceIn(0f, 2f),
        loudnessWeight = loudnessWeight.coerceIn(0f, 2f),
        gate = gate.coerceIn(0f, 0.9f),
        releaseMs = releaseMs.coerceIn(10f, 1000f),
        hitThreshold = hitThreshold.coerceIn(0.05f, 1f),
    )
}

/**
 * 구간 하나에 대한 진동 지시.
 * - [amplitude]: 0..settings.intensity (절대 1을 넘지 않는다)
 * - [sharpness]: 0..1, 높을수록 날카로운 느낌(엔벨로프·주파수 제어가 되는 기기에서만 쓴다)
 * - [hit]: 이 구간에서 타격이 시작됐는가
 * - [hitStrength]: 타격 세기 0..intensity
 */
data class HapticFrame(
    val amplitude: Float,
    val sharpness: Float,
    val hit: Boolean,
    val hitStrength: Float,
)

/**
 * [FrameFeatures]를 [HapticFrame]으로 바꾼다. 상태(감쇠)를 가지므로 스트림마다 하나씩 쓴다.
 */
class HapticMapper(private val frameMs: Int = 10, settings: HapticSettings = HapticSettings()) {
    var settings: HapticSettings = settings.sanitized()
        set(value) { field = value.sanitized() }

    private var level = 0f
    private var prevTransient = 0f

    fun map(f: FrameFeatures): HapticFrame {
        val s = settings
        if (s.intensity <= 0f) {
            level = 0f
            prevTransient = f.transient
            return HapticFrame(0f, 0f, false, 0f)
        }
        val gated = f.loudness >= s.gate || f.bass >= s.gate
        val target = if (!gated) 0f else {
            val body = max(s.bassWeight * f.bass, s.loudnessWeight * f.loudness)
            val punch = s.transientWeight * f.transient
            // 손으로 느끼는 세기는 진폭에 비례하지 않으므로 약한 쪽을 조금 끌어올린다.
            max(body, punch).coerceIn(0f, 1f).pow(0.8f)
        }
        // 올라갈 때는 즉시, 내려갈 때는 releaseMs 시간 상수로.
        level = if (target >= level) target else {
            val k = frameMs / (s.releaseMs + frameMs)
            level + k * (target - level)
        }
        if (level < 0.01f) level = 0f

        // 타격: 충격이 문턱을 위로 넘는 순간(연속 구간에서 매번 터지지 않게).
        val hit = gated && f.transient >= s.hitThreshold && prevTransient < s.hitThreshold
        prevTransient = f.transient

        val amplitude = (level * s.intensity).coerceIn(0f, s.intensity)
        // 고음 비율이 높거나 충격이 강하면 날카롭게, 저음 위주면 부드럽게.
        val sharpness = (0.6f * f.brightness + 0.4f * f.transient * (1f - f.bass)).coerceIn(0f, 1f)
        val hitStrength = if (hit) (max(f.transient, f.bass) * s.intensity).coerceIn(0f, s.intensity) else 0f
        return HapticFrame(amplitude, sharpness, hit, hitStrength)
    }

    fun reset() {
        level = 0f
        prevTransient = 0f
    }
}
