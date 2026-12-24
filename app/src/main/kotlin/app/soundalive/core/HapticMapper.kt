package app.soundalive.core

import kotlin.math.abs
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
    /**
     * 효과음 위주: 계속 깔리는 소리(배경음악, 긴 환경음)는 줄이고 갑자기 솟는 소리에 반응한다.
     * 꺼져 있으면 소리 크기 그대로 반응한다(음악 감상용).
     */
    val effectsOnly: Boolean = true,
    /** 음높이에 따라 진동 질감(펄스 간격·날카로움)을 바꾼다. */
    val pitchTexture: Boolean = true,
    /** 좌우·퍼짐에 따라 진동 패턴을 바꾼다. */
    val spatial: Boolean = true,
    /**
     * 엔진·지속 저음 감도(0..2). 대역 분담 방식에서 계속 이어지는 낮은 소리(엔진, 배기음)의 크기 변화와 떨림을
     * 진동 세기로 옮기는 정도. 0이면 끈다. 효과음 위주여도 이 층은 남는다(거친 소리만).
     */
    val rumble: Float = 1.0f,
    /** 대역 분담 방식의 소리 크기 → 세기 곡선(0.4.0). */
    val curve: IntensityCurve = IntensityCurve(),
    /** 대역 분담 방식: 타격(primitive)이 끝난 뒤 세기 파형을 쉬는 시간(ms). 타격이 이어지는 진동에 묻히지 않게 */
    val hitGapMs: Int = 30,
    /** 세기를 무엇으로 나타낼지(0.4.2). 진폭 차이가 느껴지지 않는 기기에서 길이·펄스 수·종류로 바꾼다 */
    val strengthAxis: StrengthAxis = StrengthAxis.AMPLITUDE,
    /** 소리 크기 그대로(0.4.3): 이 크기(dBFS) 이상이면 세기 상한 */
    val directCeilDb: Float = -6f,
    /** 소리 크기 그대로: 상한에서 이만큼(dB) 아래까지를 세기로 쓰고, 그 아래는 멈춤 */
    val directRangeDb: Float = 42f,
    /** 소리 크기 그대로: 소리가 줄 때 진동이 따라 주는 시간(ms) */
    val directReleaseMs: Float = 40f,
) {
    fun sanitized() = copy(
        rumble = rumble.coerceIn(0f, 2f),
        curve = curve.sanitized(),
        hitGapMs = hitGapMs.coerceIn(0, 200),
        directCeilDb = directCeilDb.coerceIn(-30f, 0f),
        directRangeDb = directRangeDb.coerceIn(12f, 72f),
        directReleaseMs = directReleaseMs.coerceIn(10f, 300f),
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
 * - [sharpness]: 0..1, 높을수록 날카로운 느낌
 * - [pitch]: 0..1, 소리의 높낮이(질감·주파수 선택에 쓴다)
 * - [pan]: -1..1, 소리의 좌우(spatial이 꺼져 있으면 0)
 * - [width]: 0..1, 주변음처럼 퍼진 정도
 * - [hit]: 이 구간에서 타격이 시작됐는가, [hitStrength]: 타격 세기 0..intensity
 */
data class HapticFrame(
    val amplitude: Float,
    val sharpness: Float,
    val hit: Boolean,
    val hitStrength: Float,
    val pitch: Float = 0f,
    val pan: Float = 0f,
    val width: Float = 0f,
)

/**
 * [FrameFeatures]를 [HapticFrame]으로 바꾼다. 상태(감쇠)를 가지므로 스트림마다 하나씩 쓴다.
 */
class HapticMapper(private val frameMs: Int = 10, settings: HapticSettings = HapticSettings()) {
    var settings: HapticSettings = settings.sanitized()
        set(value) { field = value.sanitized() }

    private var level = 0f
    private var prevTransient = 0f
    private var pitchSmooth = 0f
    private var panSmooth = 0f

    fun map(f: FrameFeatures): HapticFrame {
        val s = settings
        if (s.intensity <= 0f) {
            level = 0f
            prevTransient = f.transient
            return HapticFrame(0f, 0f, false, 0f)
        }
        val gated = f.loudness >= s.gate || f.bass >= s.gate
        val bassTerm = if (s.effectsOnly) f.bassForeground else f.bass
        val loudTerm = if (s.effectsOnly) f.foreground else f.loudness
        // 효과음 위주일 때 충격도 배경보다 솟은 경우만 센다(음악 속 작은 타악기는 덜 반응).
        val transientTerm = if (s.effectsOnly) f.transient * (0.3f + 0.7f * max(f.foreground, f.bassForeground)) else f.transient
        val target = if (!gated) 0f else {
            val body = max(s.bassWeight * bassTerm, s.loudnessWeight * loudTerm)
            val punch = s.transientWeight * transientTerm
            var t = max(body, punch).coerceIn(0f, 1f).pow(0.8f)
            // 넓게 퍼진 주변음은 덜 세게(가운데 한 점에서 나는 소리가 더 또렷하게 느껴지도록).
            if (s.spatial) t *= 1f - 0.4f * f.width
            t
        }
        level = if (target >= level) target else {
            val k = frameMs / (s.releaseMs + frameMs)
            level + k * (target - level)
        }
        if (level < 0.01f) level = 0f

        val hitNow = gated && transientTerm >= s.hitThreshold && prevTransient < s.hitThreshold
        prevTransient = transientTerm

        // 음높이·위치는 소리가 있을 때만 갱신하고 부드럽게 따라간다(구간마다 튀지 않게).
        if (gated) {
            pitchSmooth += 0.5f * (f.pitch - pitchSmooth)
            panSmooth += 0.5f * (f.pan - panSmooth)
        }
        val pitch = if (s.pitchTexture) (if (hitNow) f.pitch else pitchSmooth).coerceIn(0f, 1f) else 0f
        val pan = if (s.spatial) (if (hitNow) f.pan else panSmooth).coerceIn(-1f, 1f) else 0f
        val width = if (s.spatial) f.width else 0f

        val amplitude = (level * s.intensity).coerceIn(0f, s.intensity)
        // 높은 소리·밝은 소리·충격은 날카롭게, 저음 위주와 퍼진 소리는 부드럽게.
        val baseSharp = if (s.pitchTexture) 0.55f * pitch + 0.25f * f.brightness + 0.2f * f.transient
        else 0.6f * f.brightness + 0.4f * f.transient * (1f - f.bass)
        val sharpness = (baseSharp * (1f - 0.5f * width)).coerceIn(0f, 1f)
        val hitStrength = if (hitNow) (max(f.transient, max(f.bass, f.loudness)) * s.intensity).coerceIn(0f, s.intensity) else 0f
        return HapticFrame(amplitude, sharpness, hitNow, hitStrength, pitch, pan, width)
    }

    fun reset() {
        level = 0f; prevTransient = 0f; pitchSmooth = 0f; panSmooth = 0f
    }

    companion object {
        /** 이보다 한쪽으로 치우친 타격은 방향 패턴으로 낸다. */
        const val PAN_THRESHOLD = 0.3f
        fun isSide(pan: Float) = abs(pan) >= PAN_THRESHOLD
    }
}
