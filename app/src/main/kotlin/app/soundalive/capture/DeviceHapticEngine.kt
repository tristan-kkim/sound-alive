package app.soundalive.capture

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.media.audiofx.HapticGenerator
import android.os.Build
import android.util.Log

/**
 * "기기 햅틱 엔진" 방식: 캡처한 소리를 이 앱의 AudioTrack으로 작게 다시 내보내고, 그 세션에 HapticGenerator를 붙여
 * 기기가 소리에서 진동을 만들게 한다(HapticGenerator는 이 앱이 재생하는 세션에만 붙는다).
 *
 * 되먹임 방지: 이 트랙은 캡처 정책을 ALLOW_CAPTURE_BY_NONE으로 둔다. 캡처 쪽(AudioPlaybackCapture)은
 * 정책이 ALLOW_CAPTURE_BY_ALL인 소리만 받으므로 이 소리는 다시 들어오지 않는다.
 * 이중 소리: 게임 소리 위에 같은 소리가 [volume] 크기로 조금 늦게 한 번 더 난다. 0이면 들리지 않지만,
 * 기기가 소리 크기를 줄인 뒤의 소리로 진동을 만들면 진동도 사라진다(기기에서 확인 필요).
 */
class DeviceHapticEngine private constructor(
    private val track: AudioTrack,
    private val generator: HapticGenerator,
) {
    fun write(stereo: ShortArray, count: Int) {
        track.write(stereo, 0, count, AudioTrack.WRITE_NON_BLOCKING)
    }

    fun setVolume(v: Float) {
        track.setVolume(v.coerceIn(0f, 0.5f))
    }

    val sessionId: Int get() = track.audioSessionId

    fun release() {
        runCatching { generator.setEnabled(false) }
        runCatching { generator.release() }
        runCatching { track.stop() }
        track.release()
    }

    companion object {
        private const val TAG = "SoundAliveEngine"

        fun isAvailable(): Boolean = Build.VERSION.SDK_INT >= 31 && runCatching { HapticGenerator.isAvailable() }.getOrDefault(false)

        /** 이 트랙을 알아보는 속성(재생 중 소리 목록에서 자기 자신을 빼는 데 쓴다) */
        fun isOwnTrack(attrs: AudioAttributes): Boolean =
            attrs.usage == AudioAttributes.USAGE_MEDIA &&
                attrs.contentType == AudioAttributes.CONTENT_TYPE_UNKNOWN &&
                attrs.allowedCapturePolicy == AudioAttributes.ALLOW_CAPTURE_BY_NONE

        /** 만들 수 없으면 이유를 담은 예외를 던진다. */
        fun create(context: Context, sampleRate: Int, volume: Float): DeviceHapticEngine {
            if (Build.VERSION.SDK_INT < 31) throw IllegalStateException("Android 12(API 31) 미만이라 HapticGenerator가 없습니다")
            if (!HapticGenerator.isAvailable()) throw IllegalStateException("이 기기는 HapticGenerator를 지원하지 않습니다")
            val am = context.getSystemService(AudioManager::class.java)
            val attrs = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_UNKNOWN)
                .setAllowedCapturePolicy(AudioAttributes.ALLOW_CAPTURE_BY_NONE)
                .setHapticChannelsMuted(false)
                .build()
            val min = AudioTrack.getMinBufferSize(sampleRate, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT)
            val track = AudioTrack.Builder()
                .setAudioAttributes(attrs)
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(sampleRate)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                        .build()
                )
                .setTransferMode(AudioTrack.MODE_STREAM)
                .setBufferSizeInBytes(maxOf(min, sampleRate / 25 * 4))
                .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
                .setSessionId(am.generateAudioSessionId())
                .build()
            val gen = try {
                HapticGenerator.create(track.audioSessionId).also { it.setEnabled(true) }
            } catch (e: Exception) {
                track.release()
                throw IllegalStateException("HapticGenerator를 붙이지 못했습니다: ${e.message}", e)
            }
            track.setVolume(volume.coerceIn(0f, 0.5f))
            track.play()
            Log.i(TAG, "engine started: session=${track.audioSessionId} sr=$sampleRate volume=$volume enabled=${gen.enabled}")
            return DeviceHapticEngine(track, gen)
        }
    }
}
