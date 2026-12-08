package app.soundalive.haptics

import android.os.Build
import android.os.VibrationEffect
import androidx.annotation.RequiresApi
import app.soundalive.AppSettings
import kotlin.math.roundToInt

/**
 * 진단 화면의 시험 진동. 모든 세기는 사용자 세기 상한([AppSettings])을 곱해서 낸다.
 */
object TestVibrations {
    private fun cap() = AppSettings.current.intensity.coerceIn(0f, 1f)

    /** level 0..1 세기로 [ms] 동안 */
    fun amplitude(level: Float, ms: Long = 400): VibrationEffect {
        val amp = (level.coerceIn(0f, 1f) * cap() * 255).roundToInt().coerceIn(1, 255)
        return VibrationEffect.createOneShot(ms, amp)
    }

    /** 세기 제어가 없는 기기에서도 차이를 느낄 수 있는 길이 시험 */
    fun onOff(ms: Long): VibrationEffect = VibrationEffect.createOneShot(ms, VibrationEffect.DEFAULT_AMPLITUDE)

    @RequiresApi(30)
    fun primitive(id: Int): VibrationEffect =
        VibrationEffect.startComposition().addPrimitive(id, cap().coerceAtLeast(0.05f)).compose()

    /** 주어진 주파수에서 일정한 세기로 약 400ms. getFrequencyProfile() 범위 안의 주파수만 넣는다. */
    @RequiresApi(36)
    fun frequency(hz: Float, level: Float = 0.8f): VibrationEffect {
        val a = (level * cap()).coerceIn(0f, 1f)
        return VibrationEffect.WaveformEnvelopeBuilder()
            .setInitialFrequencyHz(hz)
            .addControlPoint(a, hz, 30)
            .addControlPoint(a, hz, 370)
            .addControlPoint(0f, hz, 30)
            .build()
    }

    /** 최저 → 최고 주파수로 2초 동안 훑기 */
    @RequiresApi(36)
    fun sweep(minHz: Float, maxHz: Float, maxControlPointMs: Long): VibrationEffect {
        val a = (0.7f * cap()).coerceIn(0f, 1f)
        val steps = 8
        val per = (2000L / steps).coerceAtMost(maxControlPointMs.takeIf { it > 0 } ?: 2000L)
        val b = VibrationEffect.WaveformEnvelopeBuilder().setInitialFrequencyHz(minHz)
        b.addControlPoint(a, minHz, 30)
        for (i in 1..steps) {
            b.addControlPoint(a, minHz + (maxHz - minHz) * i / steps, per)
        }
        b.addControlPoint(0f, maxHz, 30)
        return b.build()
    }

    /** 날카로움(0..1) 시험: BasicEnvelopeBuilder */
    @RequiresApi(36)
    fun sharpness(s: Float): VibrationEffect {
        val i = cap()
        return VibrationEffect.BasicEnvelopeBuilder()
            .setInitialSharpness(s)
            .addControlPoint(i, s, 20)
            .addControlPoint(i, s, 300)
            .addControlPoint(0f, s, 40)
            .build()
    }

    fun supportsFrequencyTests(r: VibratorReport) =
        Build.VERSION.SDK_INT >= 36 && r.envelopeSupported && r.frequency != null
}
