package app.soundalive.core

/**
 * 소리 → 특징 → 진동 지시 → 진동 명령을 한 줄로 잇는다.
 * 시험용 소리 재생과 실시간 캡처가 같은 경로를 쓴다.
 */
class HapticPipeline(
    sampleRate: Int,
    mode: HapticMode,
    settings: HapticSettings = HapticSettings(),
    frameMs: Int = 10,
    chunkFrames: Int = 3,
    minControlPointMs: Long = 10,
) {
    data class Step(val index: Long, val features: FrameFeatures, val frame: HapticFrame, val command: VibrationCommand?)

    val extractor = FeatureExtractor(sampleRate, frameMs)
    val mapper = HapticMapper(frameMs, settings)
    val planner = VibrationPlanner(mode, frameMs, chunkFrames, minControlPointMs = minControlPointMs)
    private var index = 0L

    var settings: HapticSettings
        get() = mapper.settings
        set(value) { mapper.settings = value }

    var gainDb: Float
        get() = extractor.gainDb
        set(value) { extractor.gainDb = value }

    /** 효과음으로 보기 시작하는 "배경보다 솟은 정도"(dB). 클수록 음악에 덜 반응한다. */
    var effectsThresholdDb: Float
        get() = extractor.foregroundThresholdDb
        set(value) { extractor.foregroundThresholdDb = value }

    fun process(samples: FloatArray, offset: Int = 0, length: Int = samples.size - offset, out: (Step) -> Unit) {
        extractor.process(samples, offset, length) { f ->
            val h = mapper.map(f)
            out(Step(index++, f, h, planner.process(h)))
        }
    }

    /** 스테레오 인터리브 입력. [frames]는 L/R 쌍 개수. */
    fun processStereo(interleaved: FloatArray, offsetFrames: Int = 0, frames: Int = interleaved.size / 2 - offsetFrames, out: (Step) -> Unit) {
        extractor.processStereo(interleaved, offsetFrames, frames) { f ->
            val h = mapper.map(f)
            out(Step(index++, f, h, planner.process(h)))
        }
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
        extractor.reset(); mapper.reset(); planner.reset(); index = 0
    }
}
