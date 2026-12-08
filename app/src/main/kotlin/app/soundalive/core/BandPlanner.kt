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
        val amplitude = (bassLevel * cap).coerceIn(0f, cap)

        val primitive = pickPrimitive(f, levels, cap)
        if (primitive != null) {
            chunk.clear()
            val dur = primitiveDurationsMs[primitive.kind] ?: primitive.kind.defaultDurationMs
            suppressUntil = frame + (dur + frameMs - 1) / frameMs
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

    /** 대역 크기(dBFS)를 그 대역의 최근 최대 기준 진폭(0..1)으로. dB 차이를 그대로 옮긴다. */
    private fun gain(levelDb: Float, band: Int): Float {
        if (levelDb < ABS_GATE_DB) return 0f
        val rel = levelDb - peak[band]
        if (rel <= -RANGE_DB) return 0f
        return 10f.pow(rel / 20f).coerceIn(0f, 1f)
    }

    fun reset() {
        peak.fill(REF_FLOOR_DB); lastPrimitiveFrame.fill(-1000); sustainCounter.fill(0)
        frame = 0; bassLevel = 0f; suppressUntil = -1; active = false; chunk.clear()
        lastSentAmp = -1; lastSentFrame = -1000; pending = null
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

        fun combineDb(a: Float, b: Float): Float {
            val p = 10.0.pow(a / 10.0) + 10.0.pow(b / 10.0)
            return if (p <= 0.0) -180f else (10 * log10(p)).toFloat()
        }
    }
}
