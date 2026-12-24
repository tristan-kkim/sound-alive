package app.soundalive.core

/**
 * 소리 → 특징 → 진동 지시 → 진동 명령을 한 줄로 잇는다.
 * 시험용 소리 재생과 실시간 캡처가 같은 경로를 쓴다.
 * [HapticMode.PITCH]이면 [PitchPlanner]가, [HapticMode.DIRECT]이면 [DirectPlanner]가, [HapticMode.BANDS]이면 [BandPlanner]가, 나머지는 [HapticMapper] + [VibrationPlanner]가 명령을 만든다.
 */
class HapticPipeline(
    sampleRate: Int,
    val mode: HapticMode,
    settings: HapticSettings = HapticSettings(),
    frameMs: Int = 10,
    chunkFrames: Int = 3,
    minControlPointMs: Long = 10,
    /** 대역 분담 방식의 세기 파형 묶음(10ms 단위) */
    bandChunkFrames: Int = 4,
    /** 기기가 알려 준 primitive 길이(없으면 기본값) */
    primitiveDurationsMs: Map<PrimitiveKind, Long> = PrimitiveKind.entries.associateWith { it.defaultDurationMs },
    /** 모터가 세기(진폭) 제어를 못 하면 소리 크기 그대로 방식은 세기를 켜진 시간 비율로 나타낸다 */
    val amplitudeControl: Boolean = true,
) {
    data class Step(val index: Long, val features: FrameFeatures, val frame: HapticFrame, val command: VibrationCommand?)

    val extractor = FeatureExtractor(sampleRate, frameMs)
    val mapper = HapticMapper(frameMs, settings)
    val planner = VibrationPlanner(mode, frameMs, chunkFrames, minControlPointMs = minControlPointMs)
    val bandPlanner: BandPlanner? =
        if (mode == HapticMode.BANDS) BandPlanner(frameMs, bandChunkFrames, settings, primitiveDurationsMs) else null
    val directPlanner: DirectPlanner? =
        if (mode == HapticMode.DIRECT) DirectPlanner(frameMs, chunkFrames, settings) else null

    val pitchPlanner: PitchPlanner? =
        if (mode == HapticMode.PITCH) PitchPlanner(frameMs, settings) else null

    init { if (mode == HapticMode.PITCH) extractor.pitchTracking = true }

    /** 진폭 제어가 없는 기기의 소리 크기 그대로: 세기 → 60ms 중 켜진 시간 비율(상한 진폭으로) */
    private val onOffEncoder: StrengthEncoder? =
        if (mode == HapticMode.DIRECT && !amplitudeControl) StrengthEncoder(StrengthAxis.LENGTH).also { it.cap = settings.intensity } else null

    /** 세기 표현(0.4.2). 진폭 그대로면 명령을 바꾸지 않는다 */
    val encoder = StrengthEncoder().also { it.configure(settings); it.primitiveDurationsMs = primitiveDurationsMs }
    private var index = 0L

    var settings: HapticSettings
        get() = mapper.settings
        set(value) {
            mapper.settings = value
            bandPlanner?.settings = value
            encoder.configure(value)
            directPlanner?.settings = value
            pitchPlanner?.settings = value
            onOffEncoder?.cap = value.intensity.coerceIn(0f, 1f)
        }

    var gainDb: Float
        get() = extractor.gainDb
        set(value) { extractor.gainDb = value }

    /** 효과음으로 보기 시작하는 "배경보다 솟은 정도"(dB). 클수록 음악에 덜 반응한다. */
    var effectsThresholdDb: Float
        get() = extractor.foregroundThresholdDb
        set(value) { extractor.foregroundThresholdDb = value }

    private fun step(f: FrameFeatures): Step {
        val bp = bandPlanner
        val dp = directPlanner
        val pp = pitchPlanner
        if (pp != null) {
            // 펄스 하나하나가 짧은 파형이라 진폭 제어가 없는 모터도 켜짐/꺼짐으로 간격을 그대로 낸다
            val o = pp.process(f)
            return Step(index++, f, o.frame, o.command)
        }
        if (dp != null) {
            val now = index * frameStepMs
            val o = dp.process(f)
            val enc = onOffEncoder
            val cmd = if (enc == null) o.command else enc.encode(o.command, now)
            return Step(index++, f, o.frame, cmd)
        }
        return if (bp != null) {
            val now = index * frameStepMs
            val o = bp.process(f)
            Step(index++, f, o.frame, encoder.encode(o.command, now))
        } else {
            // 세기 표현은 대역 분담에만 쓴다. 다른 방식의 타격은 짧은 파형이라 펄스로 자르면 사라질 수 있다
            val h = mapper.map(f)
            Step(index++, f, h, planner.process(h))
        }
    }

    private val frameStepMs = frameMs.toLong()

    fun process(samples: FloatArray, offset: Int = 0, length: Int = samples.size - offset, out: (Step) -> Unit) {
        extractor.process(samples, offset, length) { out(step(it)) }
    }

    /** 스테레오 인터리브 입력. [frames]는 L/R 쌍 개수. */
    fun processStereo(interleaved: FloatArray, offsetFrames: Int = 0, frames: Int = interleaved.size / 2 - offsetFrames, out: (Step) -> Unit) {
        extractor.processStereo(interleaved, offsetFrames, frames) { out(step(it)) }
    }

    fun processStereoAll(interleaved: FloatArray): List<Step> {
        val list = ArrayList<Step>()
        processStereo(interleaved) { list.add(it) }
        return list
    }

    fun processAll(samples: FloatArray): List<Step> {
        val list = ArrayList<Step>()
        process(samples) { list.add(it) }
        return list
    }

    fun reset() {
        extractor.reset(); mapper.reset(); planner.reset(); bandPlanner?.reset(); directPlanner?.reset(); pitchPlanner?.reset(); encoder.reset(); index = 0
    }
}
