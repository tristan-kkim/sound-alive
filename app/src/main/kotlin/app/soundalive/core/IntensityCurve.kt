package app.soundalive.core

import kotlin.math.pow

/**
 * 소리 크기 차이(dB) → 모터 세기(0..1).
 *
 * 0.3.0은 dB를 1:1로 옮겼다(20dB 작으면 진폭 1/10). 수치상 차이는 크지만 진동 모터는 대개 정상 최대의
 * 20~30% 아래를 거의 느끼지 못하고, 그 위에서는 세기 차이가 작게 느껴진다. 그래서 작은 소리는 "안 느껴짐",
 * 큰 소리는 "모두 비슷하게 셈"으로 뭉쳐 일률적으로 느껴질 수 있다.
 *
 * [Kind.PERCEPTUAL]: 느껴지는 범위([floor]~1)에 dB를 고르게 펼친다.
 *   세기 = floor + (1 - floor) × (1 + 상대dB / 범위). 범위 = 30dB / [contrast].
 *   예) floor 0.25, contrast 1: 0dB → 1.0, -10dB → 0.75, -20dB → 0.5, -30dB 아래 → 0(끔).
 *   contrast 2면 범위 15dB: 0dB → 1.0, -5dB → 0.75, -10dB → 0.5. 차이가 두 배로 과장된다.
 * [Kind.LINEAR_DB]: 0.3.0과 같은 dB 1:1(비교용).
 */
data class IntensityCurve(
    val kind: Kind = Kind.PERCEPTUAL,
    /** 0이 아닌 진동의 최저 세기(0..0.6). 모터가 느끼게 해 주는 바닥값 */
    val floor: Float = 0.25f,
    /** 세기 차이 강조(0.5..3). 클수록 작은 dB 차이도 큰 세기 차이로 */
    val contrast: Float = 1f,
) {
    enum class Kind { PERCEPTUAL, LINEAR_DB }

    fun sanitized() = copy(floor = floor.coerceIn(0f, 0.6f), contrast = contrast.coerceIn(0.5f, 3f))

    val rangeDb: Float get() = BASE_RANGE_DB / contrast.coerceIn(0.5f, 3f)

    /** [relDb]: 기준(최근 최대 등)에 대한 크기, 0 이하. 결과 0이면 진동하지 않는다. */
    fun map(relDb: Float): Float {
        val r = if (relDb > 0f) 0f else relDb
        return when (kind) {
            Kind.LINEAR_DB -> if (r <= -BASE_RANGE_DB) 0f else 10f.pow(r / 20f).coerceIn(0f, 1f)
            Kind.PERCEPTUAL -> {
                val range = rangeDb
                if (r <= -range) 0f else {
                    val f = floor.coerceIn(0f, 0.6f)
                    (f + (1f - f) * (1f + r / range)).coerceIn(0f, 1f)
                }
            }
        }
    }

    companion object {
        const val BASE_RANGE_DB = 30f
    }
}
