package app.soundalive.core

import kotlin.math.sqrt

/**
 * 가속도계로 잰 진동 크기 계산(0.4.2). 안드로이드에 의존하지 않는다.
 *
 * 진동 모터의 떨림(150~250Hz)은 가속도계 표본 주기(보통 200~500Hz)보다 빨라 주파수는 읽지 않는다.
 * 축마다 평균(중력·기울기)을 빼고 남은 흔들림의 RMS만 본다. 표본이 모자라 접힌(aliasing) 성분도 에너지는 남으므로
 * 같은 조건의 단계끼리 비교하는 데는 쓸 수 있다.
 */
object MotionStats {
    /** [xyz]: x,y,z가 번갈아 놓인 배열. 축마다 평균을 뺀 크기의 RMS(m/s²) */
    fun rms(xyz: FloatArray, count: Int = xyz.size / 3): Float {
        if (count < 2) return 0f
        var mx = 0.0; var my = 0.0; var mz = 0.0
        for (i in 0 until count) { mx += xyz[3 * i]; my += xyz[3 * i + 1]; mz += xyz[3 * i + 2] }
        mx /= count; my /= count; mz /= count
        var acc = 0.0
        for (i in 0 until count) {
            val dx = xyz[3 * i] - mx; val dy = xyz[3 * i + 1] - my; val dz = xyz[3 * i + 2] - mz
            acc += dx * dx + dy * dy + dz * dz
        }
        return sqrt(acc / count).toFloat()
    }

    /** 바탕 흔들림을 빼낸 진동 크기. 둘 다 RMS라 제곱해서 뺀다 */
    fun aboveBaseline(rms: Float, baseline: Float): Float =
        sqrt((rms * rms - baseline * baseline).coerceAtLeast(0f))

    enum class Verdict(val text: String) {
        NO_SIGNAL("진동이 거의 잡히지 않았습니다. 폰을 탁자에 평평하게 놓고 다시 재 주세요."),
        FLAT("진폭을 바꿔도 실제 진동 크기가 거의 같습니다. 이 기기에서는 진폭으로 세기를 나타내기 어렵습니다. 길이·펄스 수·종류를 써 보세요."),
        WEAK("진폭에 따라 진동이 조금 달라지지만 차이가 작습니다. 손으로 구분하기 어려울 수 있습니다."),
        OK("진폭에 따라 실제 진동 크기가 달라집니다. 손으로 구분이 안 되면 시스템 진동 세기 설정·체감 문제일 수 있습니다."),
    }

    /**
     * [low], [high]: 같은 방식으로 낸 약한 단계와 강한 단계의 진동 크기(바탕 뺀 값).
     * [nominalRatio]: 넣은 진폭의 비(예: 100% / 30% = 3.3).
     */
    fun verdict(low: Float, high: Float, baseline: Float, nominalRatio: Float): Verdict {
        if (high < baseline * 2f || high <= 0f) return Verdict.NO_SIGNAL
        val r = if (low <= 0f) Float.POSITIVE_INFINITY else high / low
        return when {
            r < 1.3f -> Verdict.FLAT
            r < nominalRatio * 0.5f -> Verdict.WEAK
            else -> Verdict.OK
        }
    }
}
