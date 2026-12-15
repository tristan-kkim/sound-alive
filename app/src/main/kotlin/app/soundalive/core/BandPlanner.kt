package app.soundalive.core

import kotlin.math.log10
import kotlin.math.max
import kotlin.math.pow

/** Composition primitive 종류. 실제 상수와 지원 여부는 안드로이드 쪽에서 런타임에 고른다. */
enum class PrimitiveKind(val label: String, val defaultDurationMs: Long) {
    THUD("THUD", 40),
    CLICK("CLICK", 15),
    TICK("TICK", 10),
    LOW_TICK("LOW_TICK", 15),
}

/**
 * 대역 분담 방식(세기 제어만 되는 모터용).
 *
 * 세기 파형 하나에 모든 정보를 넣으면 모터가 빠른 출렁임을 뭉개서 일률적으로 느껴진다(docs/원인_분석.md).
 * 그래서 대역마다 역할을 나눈다.
 * - 저음(150Hz 아래): 세기 파형. 크기는 dB를 1:1로 옮긴다(최근 최대보다 20dB 작으면 진폭 1/10). 30dB 아래는 끈다.
 * - 순간 충격: 저음이 솟으면 THUD, 중음(150~2000Hz)이 솟으면 CLICK, 고음(2000Hz 위)이 솟으면 TICK.
 *   세기도 같은 dB 규칙으로 정해 큰 타격과 작은 타격이 구분된다.
 * - 효과음 위주가 꺼져 있으면(음악용) 이어지는 중음·고음도 LOW_TICK·TICK 반복으로 낸다. 간격은 그 대역이 셀수록 짧다(90~260ms).
 * - primitive가 울리는 동안(기기가 알려 준 길이)에는 저음 파형을 보내지 않아 서로 끊지 않는다.
 * - 같은 세기가 이어지면 vibrate()를 다시 부르지 않는다(모터를 다시 시작시키지 않게).
 * - 엔진 층(0.4.0): 600Hz 아래(저음+중저음)를 합친 크기로 엔진·배기음을 따라간다. 회전이 올라 소리 무게가 150Hz 위로
 *   옮겨 가도 약해지지 않는다. 짧은 평균(120ms)보다 솟고 꺼지는 떨림은 [RUMBLE_EXPANSION]배로 넓혀 배기 떨림이
 *   손에 느껴지게 한다. 효과음 위주에서는 배경 거르기가 이어지는 엔진음을 지우므로, 이 층은 거친 소리(10ms 단위로
 *   크기가 출렁이는 소리)만 통과시킨다. 매끈한 화음·베이스(배경음악)는 거친 정도가 낮아 걸러진다.
 */
class BandPlanner(
    private val frameMs: Int = 10,
    private val chunkFrames: Int = 4,
    settings: HapticSettings = HapticSettings(),
    private val primitiveDurationsMs: Map<PrimitiveKind, Long> = PrimitiveKind.entries.associateWith { it.defaultDurationMs },
) {
    var settings: HapticSettings = settings.sanitized()
        set(value) { field = value.sanitized() }

    private enum class Band { BASS, MID, HIGH }

    private val peak = FloatArray(3) { REF_FLOOR_DB }
    private val lastPrimitiveFrame = LongArray(3) { -1000 }
    private val sustainCounter = IntArray(3)
    private var frame = 0L
    private var bassLevel = 0f
    private var suppressUntil = -1L
    private var active = false
    private val chunk = ArrayList<Float>(chunkFrames)
    private var lastSentAmp = -1
    private var lastSentFrame = -1000L
    /** 다음 구간에 낼 primitive: (대역, 솟은 구간의 크기 dB) */
    private var pending: Pair<Int, Float>? = null

    // 엔진 층 상태
    private var rumblePeak = -180f
    private var rumbleShort = -180f
    private var rumblePrev = -180f
    private var rumbleSmoothPrev = -180f
    private var roughness = 0f
    /** 지금 거친 정도(0..1). 화면 표시·시험용 */
    var rumbleRoughness: Float = 0f
        private set

    data class Out(val frame: HapticFrame, val command: VibrationCommand?)

    fun process(f: FrameFeatures): Out {
        frame++
        val s = settings
        val cap = s.intensity
        val midDb = combineDb(f.lowMidDb, f.midDb)
        val levels = floatArrayOf(f.bassDb, midDb, f.highDb)
        for (i in 0..2) {
            peak[i] = max(max(levels[i], peak[i] - PEAK_DECAY_DB_PER_S * frameMs / 1000f), REF_FLOOR_DB)
        }
        if (cap <= 0f) {
            bassLevel = 0f
            chunk.clear()
            val cmd = if (active) { active = false; VibrationCommand.Stop } else null
            return Out(HapticFrame(0f, 0f, false, 0f), cmd)
        }

        // 저음 층: dB 1:1. 효과음 위주면 배경보다 솟은 만큼만.
        var bassTarget = gain(levels[0], 0)
        if (s.effectsOnly) bassTarget *= (f.bassForeground * 2f).coerceIn(0f, 1f)
        bassLevel = if (bassTarget >= bassLevel) bassTarget else bassLevel + (frameMs / (RELEASE_MS + frameMs)) * (bassTarget - bassLevel)
        if (bassLevel < 0.01f) bassLevel = 0f
        val rumble = rumbleLevel(f)
        val amplitude = (max(bassLevel, rumble) * cap).coerceIn(0f, cap)

        val primitive = pickPrimitive(f, levels, cap)
        if (primitive != null) {
            chunk.clear()
            val dur = primitiveDurationsMs[primitive.kind] ?: primitive.kind.defaultDurationMs
            suppressUntil = frame + (dur + s.hitGapMs + frameMs - 1) / frameMs
            active = true
            lastSentAmp = -1
            return Out(HapticFrame(amplitude, 0f, true, primitive.scale), primitive)
        }

        if (frame <= suppressUntil) {
            return Out(HapticFrame(amplitude, 0f, false, 0f), null)
        }
        chunk.add(amplitude)
        if (chunk.size < chunkFrames) return Out(HapticFrame(amplitude, 0f, false, 0f), null)

        val amps = IntArray(chunk.size) { VibrationPlanner.toAmp(chunk[it]) }
        chunk.clear()
        if (amps.all { it == 0 }) {
            val cmd = if (active) { active = false; lastSentAmp = -1; VibrationCommand.Stop } else null
            return Out(HapticFrame(amplitude, 0f, false, 0f), cmd)
        }
        // 같은 세기가 이어지고 직전 명령이 아직 덮고 있으면 다시 보내지 않는다.
        val steady = lastSentAmp >= 0 && amps.all { kotlin.math.abs(it - lastSentAmp) <= STEADY_TOLERANCE }
        val covered = (frame - lastSentFrame) * frameMs < chunkFrames * frameMs + HOLD_MS - frameMs
        if (steady && covered) return Out(HapticFrame(amplitude, 0f, false, 0f), null)

        val timings = LongArray(amps.size + 1) { if (it < amps.size) frameMs.toLong() else HOLD_MS }
        val withHold = amps + amps.last()
        active = true
        lastSentAmp = amps.last()
        lastSentFrame = frame
        return Out(HapticFrame(amplitude, 0f, false, 0f), VibrationCommand.Waveform(timings, withHold))
    }

    private fun pickPrimitive(f: FrameFeatures, levels: FloatArray, cap: Float): VibrationCommand.Primitive? {
        if (frame <= suppressUntil) return null
        val s = settings
        val onsets = floatArrayOf(f.bassOnset, max(f.lowMidOnset, f.midOnset), f.highOnset)
        val fgs = floatArrayOf(f.bassForeground, max(f.lowMidForeground, f.midForeground), f.highForeground)
        val kinds = arrayOf(PrimitiveKind.THUD, PrimitiveKind.CLICK, PrimitiveKind.TICK)
        val refractory = intArrayOf(80, 60, 50)
        // 새어 들어온 대역(예: 저음 타격의 시작 딸깍이 중음으로 번진 것)이 primitive를 고르지 않게,
        // 그 구간에서 가장 큰 대역보다 DOMINANCE_DB 넘게 작은 대역은 후보에서 뺀다.
        val loudest = max(levels[0], max(levels[1], levels[2]))
        var best = -1
        for (i in 0..2) {
            if (onsets[i] < ONSET_THRESHOLD) continue
            if (levels[i] < loudest - DOMINANCE_DB) continue
            if (s.effectsOnly && fgs[i] < 0.1f) continue
            if ((frame - lastPrimitiveFrame[i]) * frameMs < refractory[i]) continue
            val strength = gain(levels[i], i)
            // 우선순위: 저음 > 중음 > 고음. 타격은 대개 저음 몸통과 고음 딸깍을 함께 가지는데, 손에는 몸통이 중요하다.
            if (strength > 0.05f) { best = i; break }
        }
        // 솟은 구간은 대개 10ms 구간 중간에서 시작해 그 구간 크기가 덜 잡힌다. 한 구간(10ms) 기다렸다가
        // 두 구간 중 큰 크기로 세기를 정한다(작은 타격이 실제보다 약하게 나오지 않게).
        val p = pending
        if (p != null) {
            pending = null
            val lvl = max(p.second, levels[p.first])
            val strength = gain(lvl, p.first)
            if (strength > 0.05f) {
                sustainCounter.fill(0)
                return VibrationCommand.Primitive(kinds[p.first], (strength * cap).coerceIn(0f, cap), p.first)
            }
        }
        if (best >= 0) {
            lastPrimitiveFrame[best] = frame
            pending = best to levels[best]
            return null
        }
        if (s.effectsOnly) return null
        // 음악용: 이어지는 중음·고음을 짧은 반복으로. 저음 층이 거의 없을 때 더 잘 느껴진다.
        for (i in intArrayOf(2, 1)) {
            val rel = levels[i] - peak[i]
            if (levels[i] < ABS_GATE_DB || rel < -SUSTAIN_RANGE_DB) { sustainCounter[i] = 0; continue }
            val t = ((rel + SUSTAIN_RANGE_DB) / SUSTAIN_RANGE_DB).coerceIn(0f, 1f)
            val intervalMs = if (i == 2) 220f - 130f * t else 260f - 140f * t
            sustainCounter[i] += frameMs
            if (sustainCounter[i] >= intervalMs && (frame - lastPrimitiveFrame[i]) * frameMs >= intervalMs) {
                sustainCounter[i] = 0
                lastPrimitiveFrame[i] = frame
                val kind = if (i == 2) PrimitiveKind.TICK else PrimitiveKind.LOW_TICK
                val scale = (0.6f * gain(levels[i], i) * cap).coerceIn(0f, cap)
                if (scale > 0.03f) return VibrationCommand.Primitive(kind, scale, i)
            }
        }
        return null
    }

    /**
     * 엔진 층 세기(0..1, 상한 곱하기 전).
     * 세기 dB = (짧은 평균 - 최근 최대) + 확장 배수 × (지금 - 짧은 평균). 앞부분은 엔진이 커지면 세지고,
     * 뒷부분은 폭발 하나하나의 출렁임을 넓힌다.
     */
    private fun rumbleLevel(f: FrameFeatures): Float {
        val s = settings
        val raw = combineDb(f.bassDb, f.lowMidDb)
        // 20ms 평균: 낮은 음 하나가 10ms 구간에 반 주기만 걸려 생기는 잔떨림을 지운다
        val smooth = if (rumblePrev < -170f) raw else combineDb(raw, rumblePrev) - 3.0103f
        rumblePrev = raw
        // 기준: 최근 최대(천천히 내려옴)와 고정 기준 중 큰 것. 처음 들린 엔진이 곧바로 최대가 되지 않아
        // 공회전과 가속의 차이가 남는다.
        rumblePeak = max(smooth, rumblePeak - RUMBLE_PEAK_DECAY_DB_PER_S * frameMs / 1000f)
        val ref = max(rumblePeak, RUMBLE_REF_DB)
        val floored = max(smooth, ABS_GATE_DB)
        rumbleShort = if (rumbleShort < ABS_GATE_DB) floored else rumbleShort + (frameMs / (RUMBLE_SHORT_MS + frameMs)) * (floored - rumbleShort)
        // 거친 정도: 20ms 평균 크기가 10ms마다 얼마나 바뀌나(dB), 300ms 평균. 한 번 거칠면 몇 초 동안 엔진으로 본다.
        val delta = if (rumbleSmoothPrev < -170f || smooth < ABS_GATE_DB) 0f else kotlin.math.abs(smooth - rumbleSmoothPrev)
        rumbleSmoothPrev = smooth
        roughness += (frameMs / (ROUGH_MS + frameMs)) * (delta - roughness)
        val roughNow = ((roughness - ROUGH_LOW_DB) / (ROUGH_HIGH_DB - ROUGH_LOW_DB)).coerceIn(0f, 1f)
        rumbleRoughness = max(roughNow, rumbleRoughness - frameMs / ROUGH_HOLD_MS)
        if (s.rumble <= 0f || smooth < ABS_GATE_DB) return 0f
        val wobble = (smooth - rumbleShort).coerceIn(-RUMBLE_WOBBLE_MAX_DB, RUMBLE_WOBBLE_MAX_DB)
        var relDb = RUMBLE_SLOW_EXPANSION * (rumbleShort - ref) + RUMBLE_EXPANSION * wobble
        // 감도와 (효과음 위주일 때) 거친 정도는 dB로 깎는다. 체감 곡선의 바닥값이 약한 통과분을 부풀리지 않게.
        // 감도 100% 넘는 부분은 세기를 더하지 않고, 효과음 위주에서 매끈한 저음도 그만큼 통과시킨다.
        var weight = s.rumble.coerceAtMost(1f)
        if (s.effectsOnly) {
            val w = max(rumbleRoughness, (s.rumble - 1f).coerceIn(0f, 1f))
            // 거친 정도가 낮으면(매끈한 배경음악) 통과시키지 않는다
            if (w < ROUGH_GATE) return 0f
            weight *= w
        }
        if (weight <= 0.01f) return 0f
        relDb += 20f * log10(weight)
        val level = s.curve.map(relDb) * RUMBLE_BASE
        // 손에 거의 안 느껴지는 세기는 보내지 않는다(배경음악이 조금 새어 vibrate()만 잦아지지 않게)
        return if (level < RUMBLE_MIN) 0f else level.coerceIn(0f, 1f)
    }

    /** 대역 크기(dBFS)를 그 대역의 최근 최대 기준 진폭(0..1)으로. dB 차이를 그대로 옮긴다. */
    private fun gain(levelDb: Float, band: Int): Float {
        if (levelDb < ABS_GATE_DB) return 0f
        return settings.curve.map(levelDb - peak[band])
    }

    fun reset() {
        peak.fill(REF_FLOOR_DB); lastPrimitiveFrame.fill(-1000); sustainCounter.fill(0)
        frame = 0; bassLevel = 0f; suppressUntil = -1; active = false; chunk.clear()
        lastSentAmp = -1; lastSentFrame = -1000; pending = null
        rumblePeak = -180f; rumbleShort = -180f; rumblePrev = -180f; rumbleSmoothPrev = -180f
        roughness = 0f; rumbleRoughness = 0f
    }

    companion object {
        /** 진동으로 옮기는 범위(dB). 최근 최대보다 이만큼 작으면 끈다. */
        const val RANGE_DB = 30f
        /** 이보다 작은 소리는 대역과 관계없이 무시 */
        const val ABS_GATE_DB = -55f
        /** 기준(최근 최대)은 이보다 낮아지지 않는다: 조용한 장면 전체가 최대 세기로 부풀지 않게 */
        const val REF_FLOOR_DB = -36f
        /** 기준이 내려오는 속도. 한 번 큰 소리가 나면 몇 초 동안 그것을 기준으로 삼는다 */
        const val PEAK_DECAY_DB_PER_S = 4f
        const val RELEASE_MS = 60f
        const val HOLD_MS = 50L
        const val ONSET_THRESHOLD = 0.3f
        const val STEADY_TOLERANCE = 8
        const val SUSTAIN_RANGE_DB = 12f
        const val DOMINANCE_DB = 12f
        /** 엔진 층: 짧은 평균 시간(ms). 이보다 빠른 출렁임이 "떨림"이다 */
        const val RUMBLE_SHORT_MS = 120f
        /** 엔진 층: 떨림을 넓히는 배수. 4dB 출렁이면 진동은 10dB 출렁인다 */
        const val RUMBLE_EXPANSION = 2.5f
        /** 엔진 층: 느린 변화(가속·감속)를 넓히는 배수. 엔진이 4dB 커지면 진동은 6dB 커진다 */
        const val RUMBLE_SLOW_EXPANSION = 1.5f
        /** 엔진 층 기준: 최근 최대가 내려오는 속도, 그리고 기준의 아래 한계(dBFS, 감도 포함) */
        const val RUMBLE_PEAK_DECAY_DB_PER_S = 1.5f
        const val RUMBLE_REF_DB = -16f
        /** 떨림으로 넓히는 출렁임의 한계(dB). 소리가 막 시작할 때 짧은 평균이 늦게 따라와 생기는 큰 차이는 자른다 */
        const val RUMBLE_WOBBLE_MAX_DB = 9f
        /** 한 번 거칠다고 본 소리를 엔진으로 계속 보는 시간(ms, 1에서 0까지) */
        const val ROUGH_HOLD_MS = 6000f
        /** 엔진 층 최대(감도 100%일 때). 타격(primitive)이 엔진 위에서도 구분되게 1보다 조금 낮게 */
        const val RUMBLE_BASE = 0.85f
        const val RUMBLE_MIN = 0.06f
        /** 거친 정도 평균 시간과, 0(매끈함)·1(거침)로 보는 경계(20ms당 dB 변화) */
        const val ROUGH_MS = 300f
        /** 효과음 위주에서 엔진 층을 통과시키기 시작하는 거친 정도 */
        const val ROUGH_GATE = 0.35f
        const val ROUGH_LOW_DB = 0.6f
        const val ROUGH_HIGH_DB = 2.0f

        fun combineDb(a: Float, b: Float): Float {
            val p = 10.0.pow(a / 10.0) + 10.0.pow(b / 10.0)
            return if (p <= 0.0) -180f else (10 * log10(p)).toFloat()
        }
    }
}
