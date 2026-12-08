package app.soundalive.haptics

import android.content.Context
import android.media.AudioAttributes
import android.os.Build
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.util.Log
import app.soundalive.AppSettings
import app.soundalive.core.VibrationCommand

/**
 * [VibrationCommand]를 실제 Vibrator 호출로 옮긴다.
 *
 * 안전장치:
 * - 진폭은 항상 1..255(정상 최대)로 자른다. 255를 넘길 방법은 두지 않는다.
 * - 설정에서 진동을 끄면 아무것도 내지 않고, 끄는 순간 진행 중인 진동도 멈춘다.
 * - 엔벨로프는 기기가 알려 준 제어점 간격 범위 안으로 맞춘다.
 */
class HapticOutput(context: Context, private val report: VibratorReport) {
    val vibrator: Vibrator = VibratorReport.vibrator(context)

    @Volatile
    var commandCount = 0L
        private set

    fun execute(cmd: VibrationCommand) {
        if (!AppSettings.current.enabled) {
            if (cmd == VibrationCommand.Stop) vibrator.cancel()
            return
        }
        val effect: VibrationEffect? = when (cmd) {
            is VibrationCommand.Waveform -> {
                val amps = IntArray(cmd.amplitudes.size) { cmd.amplitudes[it].coerceIn(0, 255) }
                VibrationEffect.createWaveform(cmd.timingsMs, amps, -1)
            }
            is VibrationCommand.Pulse -> VibrationEffect.createOneShot(cmd.durationMs.coerceIn(1, 200), VibrationEffect.DEFAULT_AMPLITUDE)
            is VibrationCommand.Envelope -> envelope(cmd)
            VibrationCommand.Stop -> {
                vibrator.cancel()
                null
            }
        }
        if (effect != null) play(effect)
    }

    private fun envelope(cmd: VibrationCommand.Envelope): VibrationEffect? {
        if (Build.VERSION.SDK_INT < 36 || !report.envelopeSupported) return null
        val minMs = report.envelopeMinControlPointMs ?: 1
        val maxMs = report.envelopeMaxControlPointMs?.takeIf { it > 0 } ?: 1000
        return runCatching {
            val b = VibrationEffect.BasicEnvelopeBuilder()
                .setInitialSharpness(cmd.points.first().sharpness.coerceIn(0f, 1f))
            cmd.points.forEach {
                b.addControlPoint(it.intensity.coerceIn(0f, 1f), it.sharpness.coerceIn(0f, 1f), it.durationMs.coerceIn(minMs, maxMs))
            }
            b.build()
        }.onFailure { Log.w(TAG, "envelope build failed", it) }.getOrNull()
    }

    fun play(effect: VibrationEffect) {
        if (!AppSettings.current.enabled) return
        commandCount++
        if (Build.VERSION.SDK_INT >= 33) {
            vibrator.vibrate(effect, vibrationAttributes())
        } else {
            @Suppress("DEPRECATION")
            vibrator.vibrate(effect, AUDIO_ATTRS)
        }
    }

    /** 시험 진동용: 효과를 만들거나 내다가 실패하면 앱을 죽이지 않고 오류 문장을 돌려준다. */
    fun tryPlay(build: () -> VibrationEffect): String? = try {
        play(build())
        null
    } catch (e: Exception) {
        Log.w(TAG, "test vibration failed", e)
        "${e.javaClass.simpleName}: ${e.message}"
    }

    fun stop() = vibrator.cancel()

    companion object {
        private const val TAG = "SoundAliveHaptics"

        /**
         * 진동 용도는 여기 한 곳에서만 정한다. 게임·음악에 맞춘 진동이므로 MEDIA를 쓴다.
         * 사용자의 "미디어 진동" 세기 설정이 이 진동에 적용된다.
         */
        private var vibrationAttrs: Any? = null

        @androidx.annotation.RequiresApi(33)
        fun vibrationAttributes(): VibrationAttributes =
            (vibrationAttrs as? VibrationAttributes)
                ?: VibrationAttributes.createForUsage(VibrationAttributes.USAGE_MEDIA).also { vibrationAttrs = it }

        @Suppress("DEPRECATION")
        val AUDIO_ATTRS: AudioAttributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()
    }
}
