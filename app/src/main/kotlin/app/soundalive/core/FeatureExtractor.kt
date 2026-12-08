package app.soundalive.core

import kotlin.math.log10
import kotlin.math.max
import kotlin.math.sqrt

/**
 * 짧은 구간(기본 10ms) 하나에서 뽑은 소리 특징.
 *
 * 모든 값은 0..1로 정규화되어 있다.
 * - [loudness]: 전체 크기(전 대역 RMS를 dB로 바꿔 정규화)
 * - [bass]: 저음 에너지(약 150Hz 아래)
 * - [transient]: 순간 충격(최근 평균보다 갑자기 커진 정도)
 * - [brightness]: 고음 비율(2kHz 위 성분이 전체에서 차지하는 비율). 진동의 날카로움에 쓴다.
 * - [peak]: 구간 안 표본 절댓값의 최대(정규화 전). 0이면 완전한 무음(캡처 막힘 추정에 쓴다).
 */
data class FrameFeatures(
    val loudness: Float,
    val bass: Float,
    val transient: Float,
    val brightness: Float,
    val peak: Float,
)

/**
 * 모노 PCM(-1..1 float)을 받아 [frameMs]마다 [FrameFeatures]를 낸다.
 * 입력은 아무 길이로 나눠 넣어도 된다(내부에서 구간 경계를 이어 붙인다).
 */
class FeatureExtractor(
    val sampleRate: Int,
    val frameMs: Int = 10,
    /** 이 dBFS 이하는 0, 0dBFS 근처는 1로 본다. */
    private val floorDb: Float = -60f,
    private val ceilDb: Float = -6f,
) {
    val frameSize: Int = sampleRate * frameMs / 1000

    // 4차 저역 통과(2차 두 번) → 저음 대역
    private val bassLp1 = Biquad.lowPass(sampleRate, BASS_CUTOFF_HZ)
    private val bassLp2 = Biquad.lowPass(sampleRate, BASS_CUTOFF_HZ)
    private val highHp = Biquad.highPass(sampleRate, HIGH_CUTOFF_HZ)

    private var pos = 0
    private var sumSq = 0.0
    private var bassSumSq = 0.0
    private var highSumSq = 0.0
    private var peak = 0f

    /** 충격 검출용: 직전 구간들의 크기(dB). 처음에는 무음에서 시작했다고 본다. */
    private val recentDb = FloatArray(RECENT_FRAMES) { floorDb }
    private var recentPos = 0

    /** dB 보정(감도). 양수면 작은 소리도 크게 본다. */
    var gainDb: Float = 0f

    fun process(samples: FloatArray, offset: Int = 0, length: Int = samples.size - offset, out: (FrameFeatures) -> Unit) {
        for (i in offset until offset + length) {
            val x = samples[i]
            val b = bassLp2.process(bassLp1.process(x))
            val h = highHp.process(x)
            sumSq += x * x
            bassSumSq += b * b
            highSumSq += h * h
            val ax = if (x < 0) -x else x
            if (ax > peak) peak = ax
            pos++
            if (pos == frameSize) {
                out(finishFrame())
            }
        }
    }

    /** 한 번에 전부 처리해서 리스트로 돌려준다(오프라인 변환, 테스트용). */
    fun processAll(samples: FloatArray): List<FrameFeatures> {
        val list = ArrayList<FrameFeatures>(samples.size / frameSize + 1)
        process(samples) { list.add(it) }
        return list
    }

    fun reset() {
        bassLp1.reset(); bassLp2.reset(); highHp.reset()
        pos = 0; sumSq = 0.0; bassSumSq = 0.0; highSumSq = 0.0; peak = 0f
        recentDb.fill(floorDb); recentPos = 0
    }

    private fun finishFrame(): FrameFeatures {
        val n = frameSize.toDouble()
        val rms = sqrt(sumSq / n)
        val bassRms = sqrt(bassSumSq / n)
        val highRms = sqrt(highSumSq / n)
        val db = toDb(rms) + gainDb
        val bassDb = toDb(bassRms) + gainDb

        val loudness = normDb(db)
        // 저음은 같은 크기라도 진동으로 옮길 가치가 크므로 같은 눈금을 쓴다.
        val bass = normDb(bassDb)
        val brightness = if (rms > 1e-9) (highRms / rms).toFloat().coerceIn(0f, 1f) else 0f

        // 순간 충격: 지금 크기가 직전 약 60ms 동안의 최댓값보다 얼마나 솟았나(dB).
        // 평균이 아니라 최댓값과 비교하므로 저음 연속음의 구간별 출렁임은 충격으로 잡히지 않는다.
        // 4dB 이하는 무시, 4+18dB 이상이면 1.
        var ref = floorDb
        for (v in recentDb) if (v > ref) ref = v
        val rise = db - ref
        val transient = if (db > floorDb + 6f) ((rise - 4f) / 18f).coerceIn(0f, 1f) else 0f
        recentDb[recentPos] = max(db, floorDb)
        recentPos = (recentPos + 1) % RECENT_FRAMES

        val f = FrameFeatures(loudness, bass, transient, brightness, peak)
        pos = 0; sumSq = 0.0; bassSumSq = 0.0; highSumSq = 0.0; peak = 0f
        return f
    }

    private fun toDb(rms: Double): Float = if (rms <= 1e-9) -180f else (20 * log10(rms)).toFloat()

    private fun normDb(db: Float): Float = ((db - floorDb) / (ceilDb - floorDb)).coerceIn(0f, 1f)

    companion object {
        const val BASS_CUTOFF_HZ = 150.0
        const val HIGH_CUTOFF_HZ = 2000.0
        const val RECENT_FRAMES = 6
    }
}
