package app.soundalive.playback

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.media.audiofx.HapticGenerator
import android.os.Build
import android.util.Log
import app.soundalive.AppSettings
import app.soundalive.core.HapticPipeline
import app.soundalive.core.TestSound
import app.soundalive.core.VibrationCommand
import app.soundalive.haptics.HapticOutput
import app.soundalive.haptics.VibratorReport
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 앱에 넣은 시험용 소리를 재생하면서, 같은 소리를 변환한 진동을 재생 위치에 맞춰 낸다.
 *
 * 소리를 미리 전부 분석해 두고, 재생 중에는 AudioTrack 재생 위치를 보며 그 위치까지의 명령을 낸다.
 * HapticGenerator 모드에서는 우리 변환 대신 시스템의 오디오→햅틱 효과를 같은 트랙에 붙인다.
 */
class TestSoundPlayer(private val context: Context) {
    enum class Engine { OURS, HAPTIC_GENERATOR }

    data class State(
        val playing: TestSound? = null,
        val engine: Engine = Engine.OURS,
        val positionFrame: Int = 0,
        val amplitude: Float = 0f,
        val message: String? = null,
    )

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    @Volatile private var thread: Thread? = null
    @Volatile private var stopRequested = false

    fun play(sound: TestSound, muteAudio: Boolean, engine: Engine) {
        stop()
        stopRequested = false
        val t = Thread({ run(sound, muteAudio, engine) }, "test-sound")
        thread = t
        t.start()
    }

    fun stop() {
        stopRequested = true
        thread?.join(500)
        thread = null
    }

    private fun run(sound: TestSound, muteAudio: Boolean, engine: Engine) {
        val sr = SAMPLE_RATE
        val samples = sound.synthesize(sr)
        val report = VibratorReport.read(context)
        val output = HapticOutput(context, report)
        val settings = AppSettings.current
        val mode = AppSettings.resolveMode(report)
        val pipeline = HapticPipeline(
            sampleRate = sr,
            mode = mode,
            settings = settings.hapticSettings(),
            chunkFrames = (settings.chunkMs / 10).coerceIn(1, 10),
            minControlPointMs = report.envelopeMinControlPointMs ?: 10,
        ).apply { gainDb = settings.gainDb }
        val steps = pipeline.processAll(samples + FloatArray(sr / 2))
        val frameSize = pipeline.extractor.frameSize

        val pcm = ShortArray(samples.size) { (samples[it] * 32767f).toInt().coerceIn(-32768, 32767).toShort() }
        val audioManager = context.getSystemService(AudioManager::class.java)
        val attrs = AudioAttributes.Builder()
            // GAME 용도: 실제 게임 소리와 같은 경로. 캡처 화면에서 이 소리가 잡히는지도 볼 수 있다.
            .setUsage(AudioAttributes.USAGE_GAME)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .apply { if (engine == Engine.HAPTIC_GENERATOR) setHapticChannelsMuted(false) }
            .build()
        val track = AudioTrack.Builder()
            .setAudioAttributes(attrs)
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(sr)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build()
            )
            .setTransferMode(AudioTrack.MODE_STATIC)
            .setBufferSizeInBytes(pcm.size * 2)
            .setSessionId(audioManager.generateAudioSessionId())
            .build()
        var generator: HapticGenerator? = null
        try {
            track.write(pcm, 0, pcm.size)
            if (muteAudio) track.setVolume(0f)
            var msg: String? = null
            if (engine == Engine.HAPTIC_GENERATOR) {
                if (Build.VERSION.SDK_INT >= 31 && HapticGenerator.isAvailable()) {
                    generator = HapticGenerator.create(track.audioSessionId).also { it.setEnabled(true) }
                    msg = "HapticGenerator로 재생 중(시스템이 소리에서 진동을 만듭니다)"
                    if (muteAudio) msg += ". 소리를 끄면 진동도 함께 없어질 수 있습니다"
                } else {
                    msg = "이 기기는 HapticGenerator를 지원하지 않습니다. 우리 변환으로 재생합니다"
                }
            }
            val useOurs = generator == null
            _state.value = State(sound, if (useOurs) Engine.OURS else Engine.HAPTIC_GENERATOR, 0, 0f, msg)
            track.play()
            var next = 0
            val totalFrames = steps.size
            while (!stopRequested) {
                val head = track.playbackHeadPosition
                val frame = head / frameSize
                val done = track.playState != AudioTrack.PLAYSTATE_PLAYING || head >= samples.size
                val upTo = if (done) totalFrames else minOf(frame + 1, totalFrames)
                var amp = _state.value.amplitude
                while (next < upTo) {
                    val s = steps[next++]
                    amp = s.frame.amplitude
                    if (useOurs) s.command?.let { output.execute(it) }
                }
                _state.value = _state.value.copy(positionFrame = frame, amplitude = amp)
                if (done) break
                Thread.sleep(2)
            }
        } catch (e: Exception) {
            Log.w(TAG, "playback failed", e)
            _state.value = _state.value.copy(message = "재생 실패: ${e.message}")
        } finally {
            output.execute(VibrationCommand.Stop)
            generator?.release()
            runCatching { track.stop() }
            track.release()
            _state.value = _state.value.copy(playing = null, amplitude = 0f)
        }
    }

    companion object {
        const val SAMPLE_RATE = 48_000
        private const val TAG = "SoundAliveTest"
    }
}
