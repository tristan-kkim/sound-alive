package app.soundalive.core

import kotlin.math.log10
import kotlin.math.max
import kotlin.math.sqrt

/**
 * 짧은 구간(기본 10ms) 하나에서 뽑은 소리 특징. 값은 모두 0..1(pan만 -1..1).
 *
 * - [loudness]: 전체 크기(전 대역 RMS를 dB로 바꿔 정규화)
 * - [bass]: 저음(약 150Hz 아래)
 * - [lowMid], [mid], [high]: 150~600Hz, 600~2000Hz, 2000Hz 위 대역 크기
 * - [pitch]: 대역 에너지로 본 소리의 높낮이(0 = 저음 위주, 1 = 고음 위주)
 * - [transient]: 순간 충격(직전 60ms 최댓값보다 갑자기 커진 정도)
 * - [brightness]: 고음 비율(2kHz 위 성분 / 전체)
 * - [foreground]: 느리게 따라가는 배경 크기보다 얼마나 솟았나. 계속 깔리는 음악은 0에 가깝고 효과음은 크다.
 * - [bassForeground]: 저음 대역의 같은 값
 * - [pan]: 좌우 위치(-1 왼쪽 ~ +1 오른쪽). 모노 입력은 0.
 * - [width]: 좌우가 서로 다른 정도(0 = 가운데 한 점, 1 = 넓게 퍼짐/주변음). 모노 입력은 0.
 * - [peak]: 구간 안 표본 절댓값 최대(정규화 전). 0이면 완전한 무음.
 */
data class FrameFeatures(
    val loudness: Float,
    val bass: Float,
    val transient: Float,
    val brightness: Float,
    val peak: Float,
    val lowMid: Float = 0f,
    val mid: Float = 0f,
    val high: Float = 0f,
    val pitch: Float = 0f,
    val foreground: Float = loudness,
    val bassForeground: Float = bass,
    val pan: Float = 0f,
    val width: Float = 0f,
    /** 대역별 절대 크기(dBFS, 감도 포함). 대역 분담 방식이 다이내믹 레인지를 그대로 옮기는 데 쓴다. */
    val bassDb: Float = -180f,
    val lowMidDb: Float = -180f,
    val midDb: Float = -180f,
    val highDb: Float = -180f,
    /** 대역별 순간 충격(그 대역이 직전 60ms 최댓값보다 솟은 정도, 0..1) */
    val bassOnset: Float = 0f,
    val lowMidOnset: Float = 0f,
    val midOnset: Float = 0f,
    val highOnset: Float = 0f,
    /** 대역별 배경 대비 솟은 정도(효과음 위주 거르기용, 0..1). 저음은 [bassForeground]. */
    val lowMidForeground: Float = 0f,
    val midForeground: Float = 0f,
    val highForeground: Float = 0f,
    /** 전 대역 크기(dBFS, 감도 포함). 소리 크기 그대로 방식이 그대로 쓴다(0.4.3). */
    val levelDb: Float = -180f,
    /** 음높이(기본 주파수, Hz). 음높이가 없는 소리(잡음·무음)나 추정을 끈 방식은 0(0.4.4, [PitchTracker]) */
    val f0Hz: Float = 0f,
    /** 음이 뚜렷한 정도(0..1). 순음·악기음 0.9 이상, 잡음 0.5 아래 */
    val tonality: Float = 0f,
)

/**
 * PCM(-1..1 float)을 받아 [frameMs]마다 [FrameFeatures]를 낸다. 모노([process])와 스테레오 인터리브([processStereo]) 둘 다 받는다.
 * 입력은 아무 길이로 나눠 넣어도 된다(내부에서 구간 경계를 이어 붙인다).
 */
class FeatureExtractor(
    val sampleRate: Int,
    val frameMs: Int = 10,
    /** 이 dBFS 이하는 0, [ceilDb] 이상은 1로 본다. */
    private val floorDb: Float = -60f,
    private val ceilDb: Float = -6f,
) {
    val frameSize: Int = sampleRate * frameMs / 1000

    private val bassLp1 = Biquad.lowPass(sampleRate, BASS_CUTOFF_HZ)
    private val bassLp2 = Biquad.lowPass(sampleRate, BASS_CUTOFF_HZ)
    private val lmHp = Biquad.highPass(sampleRate, BASS_CUTOFF_HZ)
    private val lmLp = Biquad.lowPass(sampleRate, LOW_MID_CUTOFF_HZ)
    private val midHp = Biquad.highPass(sampleRate, LOW_MID_CUTOFF_HZ)
    private val midLp = Biquad.lowPass(sampleRate, HIGH_CUTOFF_HZ)
    private val highHp = Biquad.highPass(sampleRate, HIGH_CUTOFF_HZ)

    private var pos = 0
    private var sumSq = 0.0
    private var bassSumSq = 0.0
    private var lmSumSq = 0.0
    private var midSumSq = 0.0
    private var highSumSq = 0.0
    private var lSumSq = 0.0
    private var rSumSq = 0.0
    private var lrSum = 0.0
    private var peak = 0f

    /** 충격 검출용: 직전 구간들의 크기(dB). 처음에는 무음에서 시작했다고 본다. */
    private val recentDb = FloatArray(RECENT_FRAMES) { floorDb }
    private val recentBassDb = FloatArray(RECENT_FRAMES) { floorDb }
    private val recentLmDb = FloatArray(RECENT_FRAMES) { floorDb }
    private val recentMidDb = FloatArray(RECENT_FRAMES) { floorDb }
    private val recentHighDb = FloatArray(RECENT_FRAMES) { floorDb }
    private var recentPos = 0

    /**
     * 배경(계속 깔리는 소리) 크기 추정. 에너지(선형) 평균으로 따라간다: dB로 따라가면 음악이 시작될 때
     * 너무 오래 걸리고, 에너지로 따라가면 큰 차이는 빨리 메우고 작은 출렁임에는 둔하다.
     */
    private var bgPow = 0.0
    private var bgBassPow = 0.0
    private var bgLmPow = 0.0
    private var bgMidPow = 0.0
    private var bgHighPow = 0.0

    /** 음높이 추정. 계산이 들어서 음높이 방식에서만 켠다(0.4.4) */
    var pitchTracking: Boolean = false
        set(value) { field = value; pitchTracker = if (value) PitchTracker(sampleRate) else null }
    private var pitchTracker: PitchTracker? = null

    /** dB 보정(감도). 양수면 작은 소리도 크게 본다. */
    var gainDb: Float = 0f

    /** 배경보다 이만큼(dB) 솟아야 "효과음"으로 보기 시작한다. */
    var foregroundThresholdDb: Float = 5f

    fun process(samples: FloatArray, offset: Int = 0, length: Int = samples.size - offset, out: (FrameFeatures) -> Unit) {
        for (i in offset until offset + length) {
            val x = samples[i]
            push(x, x, x, out)
        }
    }

    /** 스테레오 인터리브(L, R, L, R ...). [frames]는 L/R 쌍의 개수. */
    fun processStereo(interleaved: FloatArray, offsetFrames: Int = 0, frames: Int = interleaved.size / 2 - offsetFrames, out: (FrameFeatures) -> Unit) {
        var j = offsetFrames * 2
        repeat(frames) {
            val l = interleaved[j]
            val r = interleaved[j + 1]
            j += 2
            push((l + r) * 0.5f, l, r, out)
        }
    }

    private fun push(x: Float, l: Float, r: Float, out: (FrameFeatures) -> Unit) {
        val b = bassLp2.process(bassLp1.process(x))
        val lm = lmLp.process(lmHp.process(x))
        val m = midLp.process(midHp.process(x))
        val h = highHp.process(x)
        sumSq += x * x
        bassSumSq += b * b
        lmSumSq += lm * lm
        midSumSq += m * m
        highSumSq += h * h
        lSumSq += l * l
        rSumSq += r * r
        lrSum += l * r
        val al = if (l < 0) -l else l
        val ar = if (r < 0) -r else r
        val ax = max(al, ar)
        if (ax > peak) peak = ax
        pitchTracker?.push(x)
        pos++
        if (pos == frameSize) out(finishFrame())
    }

    fun processAll(samples: FloatArray): List<FrameFeatures> {
        val list = ArrayList<FrameFeatures>(samples.size / frameSize + 1)
        process(samples) { list.add(it) }
        return list
    }

    fun processStereoAll(interleaved: FloatArray): List<FrameFeatures> {
        val list = ArrayList<FrameFeatures>(interleaved.size / 2 / frameSize + 1)
        processStereo(interleaved) { list.add(it) }
        return list
    }

    fun reset() {
        listOf(bassLp1, bassLp2, lmHp, lmLp, midHp, midLp, highHp).forEach { it.reset() }
        clearAccum()
        listOf(recentDb, recentBassDb, recentLmDb, recentMidDb, recentHighDb).forEach { it.fill(floorDb) }
        recentPos = 0
        pitchTracker?.reset()
        bgPow = 0.0; bgBassPow = 0.0; bgLmPow = 0.0; bgMidPow = 0.0; bgHighPow = 0.0
    }

    private fun clearAccum() {
        pos = 0; sumSq = 0.0; bassSumSq = 0.0; lmSumSq = 0.0; midSumSq = 0.0; highSumSq = 0.0
        lSumSq = 0.0; rSumSq = 0.0; lrSum = 0.0; peak = 0f
    }

    private fun finishFrame(): FrameFeatures {
        val n = frameSize.toDouble()
        val rms = sqrt(sumSq / n)
        val bassRms = sqrt(bassSumSq / n)
        val lmRms = sqrt(lmSumSq / n)
        val midRms = sqrt(midSumSq / n)
        val highRms = sqrt(highSumSq / n)
        val db = toDb(rms) + gainDb
        val bassDb = toDb(bassRms) + gainDb

        val loudness = normDb(db)
        val bass = normDb(bassDb)
        val lmDb = toDb(lmRms) + gainDb
        val midDb = toDb(midRms) + gainDb
        val highDb = toDb(highRms) + gainDb
        val lowMid = normDb(lmDb)
        val mid = normDb(midDb)
        val high = normDb(highDb)
        val brightness = if (rms > 1e-9) (highRms / rms).toFloat().coerceIn(0f, 1f) else 0f

        // 음높이: 네 대역 에너지의 무게중심(대역 위치 0, 1/3, 2/3, 1).
        val eB = bassRms * bassRms
        val eL = lmRms * lmRms
        val eM = midRms * midRms
        val eH = highRms * highRms
        val eSum = eB + eL + eM + eH
        val pitch = if (eSum > 1e-12) ((eL / 3 + eM * 2 / 3 + eH) / eSum).toFloat().coerceIn(0f, 1f) else 0f

        // 순간 충격: 직전 약 60ms 최댓값보다 얼마나 솟았나. 4dB 이하는 0, 22dB 이상이면 1.
        // 전 대역과 저음 대역을 따로 보고 큰 쪽을 쓴다(음악 위의 타격·폭발은 저음 대역에서 먼저 솟는다).
        val bassOnset = rise(bassDb, recentBassDb)
        val lmOnset = rise(lmDb, recentLmDb)
        val midOnset = rise(midDb, recentMidDb)
        val highOnset = rise(highDb, recentHighDb)
        val transient = max(rise(db, recentDb), bassOnset)
        recentDb[recentPos] = max(db, floorDb)
        recentBassDb[recentPos] = max(bassDb, floorDb)
        recentLmDb[recentPos] = max(lmDb, floorDb)
        recentMidDb[recentPos] = max(midDb, floorDb)
        recentHighDb[recentPos] = max(highDb, floorDb)
        recentPos = (recentPos + 1) % RECENT_FRAMES

        // 배경 대비 솟은 정도. 계속 깔리는 소리(배경음악, 엔진음)는 배경이 따라잡아 0에 가까워진다.
        val pow = rms * rms
        val bassPow = bassRms * bassRms
        val foreground = excess(db, bgPow)
        val bassForeground = excess(bassDb, bgBassPow)
        val lmFg = excess(lmDb, bgLmPow)
        val midFg = excess(midDb, bgMidPow)
        val highFg = excess(highDb, bgHighPow)
        bgPow = follow(bgPow, pow)
        bgBassPow = follow(bgBassPow, bassPow)
        bgLmPow = follow(bgLmPow, lmRms * lmRms)
        bgMidPow = follow(bgMidPow, midRms * midRms)
        bgHighPow = follow(bgHighPow, highRms * highRms)

        // 방향: 좌우 크기 비로 위치. 퍼짐은 "양쪽 다 소리가 나는데 서로 닮지 않은 정도"
        // (1 - 상관계수) × (작은 쪽 / 큰 쪽). 한쪽에서만 나는 소리는 퍼짐 0, 좌우가 같은 소리도 0.
        val lR = sqrt(lSumSq / n)
        val rR = sqrt(rSumSq / n)
        val pan = if (lR + rR > 1e-9) ((rR - lR) / (rR + lR)).toFloat().coerceIn(-1f, 1f) else 0f
        val width = if (lR > 1e-9 && rR > 1e-9) {
            val corr = (lrSum / sqrt(lSumSq * rSumSq)).coerceIn(-1.0, 1.0)
            ((1 - corr) * minOf(lR, rR) / maxOf(lR, rR)).toFloat().coerceIn(0f, 1f)
        } else 0f

        val f = FrameFeatures(
            loudness = loudness, bass = bass, transient = transient, brightness = brightness, peak = peak,
            lowMid = lowMid, mid = mid, high = high, pitch = pitch,
            foreground = foreground, bassForeground = bassForeground, pan = pan, width = width,
            bassDb = bassDb, lowMidDb = lmDb, midDb = midDb, highDb = highDb,
            bassOnset = bassOnset, lowMidOnset = lmOnset, midOnset = midOnset, highOnset = highOnset,
            lowMidForeground = lmFg, midForeground = midFg, highForeground = highFg,
            levelDb = db,
            f0Hz = pitchTracker?.let { it.analyze(); it.hz } ?: 0f,
            tonality = pitchTracker?.tonality ?: 0f,
        )
        clearAccum()
        return f
    }

    private fun rise(db: Float, recent: FloatArray): Float {
        if (db <= floorDb + 6f) return 0f
        var ref = floorDb
        for (v in recent) if (v > ref) ref = v
        return ((db - ref - 4f) / 18f).coerceIn(0f, 1f)
    }

    private fun excess(db: Float, bgPow: Double): Float {
        if (db <= floorDb + 6f) return 0f
        val bgDb = toDb(sqrt(bgPow)) + gainDb
        return ((db - max(bgDb, floorDb) - foregroundThresholdDb) / 12f).coerceIn(0f, 1f)
    }

    private fun follow(bg: Double, p: Double): Double {
        val tau = if (p > bg) BG_RISE_MS else BG_FALL_MS
        return bg + (frameMs / (tau + frameMs)) * (p - bg)
    }

    private fun toDb(rms: Double): Float = if (rms <= 1e-9) -180f else (20 * log10(rms)).toFloat()

    private fun normDb(db: Float): Float = ((db - floorDb) / (ceilDb - floorDb)).coerceIn(0f, 1f)

    companion object {
        const val BASS_CUTOFF_HZ = 150.0
        const val LOW_MID_CUTOFF_HZ = 600.0
        const val HIGH_CUTOFF_HZ = 2000.0
        const val RECENT_FRAMES = 6
        const val BG_RISE_MS = 800.0
        const val BG_FALL_MS = 300.0
    }
}
