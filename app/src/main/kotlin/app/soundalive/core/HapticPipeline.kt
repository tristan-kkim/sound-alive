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

    fun process(samples: FloatArray, offset: Int = 0, length: Int = samples.size - offset, out: (Step) -> Unit) {
        extractor.process(samples, offset, length) { f ->
            val h = mapper.map(f)
            out(Step(index++, f, h, planner.process(h)))
        }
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
