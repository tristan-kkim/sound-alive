package app.soundalive.haptics

import android.content.Context
import android.media.AudioAttributes
import android.os.Build
import android.os.CombinedVibration
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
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
 * - 모터가 둘 이상이면(설정에서 켰을 때) 좌우 위치에 따라 두 모터에 세기를 나눈다. 각 모터는 원래 세기를 넘지 않는다.
 */
class HapticOutput(context: Context, private val report: VibratorReport) {
    val vibrator: Vibrator = VibratorReport.vibrator(context)
    private val manager: VibratorManager? =
        if (Build.VERSION.SDK_INT >= 31) context.getSystemService(VibratorManager::class.java) else null

    @Volatile
    var commandCount = 0L
        private set

    fun execute(cmd: VibrationCommand) {
        if (!AppSettings.current.enabled) {
            if (cmd == VibrationCommand.Stop) stop()
            return
        }
        if (cmd is VibrationCommand.Waveform && splitAcrossMotors()) {
            if (playSplit(cmd)) return
        }
        val effect: VibrationEffect? = when (cmd) {
            is VibrationCommand.Waveform -> waveform(cmd.timingsMs, cmd.amplitudes, 1f)
            is VibrationCommand.Pulse -> VibrationEffect.createOneShot(cmd.durationMs.coerceIn(1, 200), VibrationEffect.DEFAULT_AMPLITUDE)
            is VibrationCommand.Envelope -> envelope(cmd)
            is VibrationCommand.Frequency -> frequency(cmd)
            is VibrationCommand.Primitive -> primitive(cmd)
            is VibrationCommand.Composition -> composition(cmd)
            VibrationCommand.Stop -> {
                stop()
                null
            }
        }
        if (effect != null) play(effect)
    }

    private fun waveform(timings: LongArray, amps: IntArray, gain: Float): VibrationEffect {
        val a = IntArray(amps.size) { (amps[it] * gain.coerceIn(0f, 1f)).toInt().coerceIn(0, 255) }
        return VibrationEffect.createWaveform(timings, a, -1)
    }

    /** 모터가 둘 이상이고 사용자가 켰을 때만. 어느 모터가 왼쪽인지는 알 수 없어 설정으로 바꿀 수 있게 했다. */
    private fun splitAcrossMotors(): Boolean =
        Build.VERSION.SDK_INT >= 33 && AppSettings.current.splitMotors && (report.vibratorIds?.size ?: 0) >= 2

    private fun playSplit(cmd: VibrationCommand.Waveform): Boolean {
        if (Build.VERSION.SDK_INT < 33) return false
        val ids = report.vibratorIds ?: return false
        val (idA, idB) = if (AppSettings.current.swapMotors) ids[1] to ids[0] else ids[0] to ids[1]
        // pan -1(왼쪽): 왼쪽 모터 100%, 오른쪽 0% / 가운데: 둘 다 100%
        val gainLeft = (1f - cmd.pan).coerceIn(0f, 1f)
        val gainRight = (1f + cmd.pan).coerceIn(0f, 1f)
        return runCatching {
            val combined = CombinedVibration.startParallel()
                .addVibrator(idA, waveform(cmd.timingsMs, cmd.amplitudes, gainLeft))
                .addVibrator(idB, waveform(cmd.timingsMs, cmd.amplitudes, gainRight))
                .combine()
            commandCount++
            manager!!.vibrate(combined, vibrationAttributes())
            true
        }.onFailure { Log.w(TAG, "split vibration failed", it) }.getOrDefault(false)
    }

    /**
     * primitive를 Composition으로. 기기가 그 primitive를 지원하지 않으면 비슷한 것으로, 그것도 없으면
     * 같은 세기의 짧은 진동으로 낸다. scale은 이미 세기 상한 안이다.
     */
    private fun primitive(cmd: VibrationCommand.Primitive): VibrationEffect? {
        val scale = cmd.scale.coerceIn(0f, 1f)
        if (scale <= 0f) return null
        if (Build.VERSION.SDK_INT >= 31) {
            val order = when (cmd.kind) {
                app.soundalive.core.PrimitiveKind.THUD -> listOf("THUD", "LOW_TICK", "CLICK")
                app.soundalive.core.PrimitiveKind.CLICK -> listOf("CLICK", "TICK")
                app.soundalive.core.PrimitiveKind.TICK -> listOf("TICK", "CLICK")
                app.soundalive.core.PrimitiveKind.LOW_TICK -> listOf("LOW_TICK", "TICK", "CLICK")
            }
            val name = order.firstOrNull { report.primitives?.get(it) == true }
            val id = name?.let { primitiveId(it) }
            if (id != null) {
                lastPrimitive = name
                return runCatching { VibrationEffect.startComposition().addPrimitive(id, scale).compose() }.getOrNull()
            }
        }
        lastPrimitive = "pulse"
        val ms = (cmd.kind.defaultDurationMs).coerceIn(8, 40)
        val amp = app.soundalive.core.VibrationPlanner.toAmp(scale)
        return if (amp > 0) VibrationEffect.createOneShot(ms, amp) else null
    }

    /** 이 기기가 지원하는 primitive 이름(대체 순서대로 찾는다). 없으면 null */
    private fun supportedName(kind: app.soundalive.core.PrimitiveKind): String? {
        val order = when (kind) {
            app.soundalive.core.PrimitiveKind.THUD -> listOf("THUD", "LOW_TICK", "CLICK")
            app.soundalive.core.PrimitiveKind.CLICK -> listOf("CLICK", "TICK")
            app.soundalive.core.PrimitiveKind.TICK -> listOf("TICK", "CLICK")
            app.soundalive.core.PrimitiveKind.LOW_TICK -> listOf("LOW_TICK", "TICK", "CLICK")
        }
        return order.firstOrNull { report.primitives?.get(it) == true }
    }

    /**
     * primitive 여러 개(세기 표현: 횟수·종류). 지원하지 않는 primitive는 비슷한 것으로, 하나도 없으면
     * 같은 간격의 짧은 진동으로 낸다.
     */
    private fun composition(cmd: VibrationCommand.Composition): VibrationEffect? {
        val parts = cmd.parts.filter { it.scale > 0f }
        if (parts.isEmpty()) return null
        if (Build.VERSION.SDK_INT >= 31) {
            val names = parts.map { supportedName(it.kind) }
            if (names.all { it != null }) {
                lastPrimitive = names.joinToString("+")
                return runCatching {
                    val c = VibrationEffect.startComposition()
                    parts.forEachIndexed { i, p -> c.addPrimitive(primitiveId(names[i]!!)!!, p.scale.coerceIn(0f, 1f), p.delayMs.coerceAtLeast(0)) }
                    c.compose()
                }.onFailure { Log.w(TAG, "composition failed", it) }.getOrNull()
            }
        }
        lastPrimitive = "pulse×${parts.size}"
        val t = ArrayList<Long>(); val a = ArrayList<Int>()
        parts.forEachIndexed { i, p ->
            if (i > 0) { t.add(p.delayMs.toLong()); a.add(0) }
            t.add(p.kind.defaultDurationMs.coerceIn(8, 40)); a.add(app.soundalive.core.VibrationPlanner.toAmp(p.scale).coerceAtLeast(1))
        }
        return VibrationEffect.createWaveform(t.toLongArray(), a.toIntArray(), -1)
    }

    /** 화면 표시용: 마지막으로 낸 primitive 이름(대체된 것 포함) */
    @Volatile
    var lastPrimitive: String? = null
        private set

    /** pitch(0..1) → 기기의 쓸 만한 주파수 범위 안의 Hz. 범위 밖 주파수는 재생되지 않으므로 반드시 안으로 자른다. */
    private fun pitchToHz(pitch: Float): Float? {
        val f = report.frequency ?: return null
        val lo = f.usableMinHz
        val hi = f.usableMaxHz
        if (!(hi > lo)) return null
        return (lo + (hi - lo) * pitch.coerceIn(0f, 1f)).coerceIn(f.minHz, f.maxHz)
    }

    private fun frequency(cmd: VibrationCommand.Frequency): VibrationEffect? {
        if (Build.VERSION.SDK_INT < 36 || !report.envelopeSupported || report.frequency == null) {
            // 주파수 제어가 없으면 같은 세기 waveform으로 낸다.
            val t = LongArray(cmd.points.size) { cmd.points[it].durationMs }
            val a = IntArray(cmd.points.size) { app.soundalive.core.VibrationPlanner.toAmp(cmd.points[it].amplitude) }
            return if (a.any { it > 0 }) VibrationEffect.createWaveform(t, a, -1) else null
        }
        val minMs = report.envelopeMinControlPointMs ?: 1
        val maxMs = report.envelopeMaxControlPointMs?.takeIf { it > 0 } ?: 1000
        // 제어점 최소 간격보다 짧은 점은 이웃과 합친다.
        val merged = ArrayList<app.soundalive.core.FrequencyPoint>()
        var accA = 0f; var accP = 0f; var accMs = 0L; var cnt = 0
        for (p in cmd.points) {
            accA = maxOf(accA, p.amplitude); accP += p.pitch; accMs += p.durationMs; cnt++
            if (accMs >= minMs) {
                merged += app.soundalive.core.FrequencyPoint(accA, accP / cnt, accMs)
                accA = 0f; accP = 0f; accMs = 0; cnt = 0
            }
        }
        if (cnt > 0) merged += app.soundalive.core.FrequencyPoint(accA, accP / cnt, maxOf(accMs, minMs))
        return runCatching {
            val first = pitchToHz(merged.first().pitch)!!
            // 첫 점까지 0에서 올라오는 시간은 가장 짧게(빌더가 항상 0에서 시작한다).
            val b = VibrationEffect.WaveformEnvelopeBuilder().setInitialFrequencyHz(first)
            merged.forEachIndexed { i, p ->
                val d = if (i == 0) minMs else p.durationMs.coerceIn(minMs, maxMs)
                b.addControlPoint(p.amplitude.coerceIn(0f, 1f), pitchToHz(p.pitch)!!, d)
            }
            b.build()
        }.onFailure { Log.w(TAG, "frequency build failed", it) }.getOrNull()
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

    /**
     * 진단 화면 전용: 같은 효과를 다른 진동 용도로 낸다. 용도마다 시스템의 진동 세기 설정(미디어·터치·알림 등)이
     * 따로 곱해지므로, 용도를 바꿔 차이가 생기면 모터가 아니라 시스템 세기 조정 쪽 문제다. 변환은 늘 MEDIA를 쓴다.
     */
    fun tryPlayWithUsage(usage: Int, build: () -> VibrationEffect): String? {
        if (!AppSettings.current.enabled) return null
        if (Build.VERSION.SDK_INT < 33) return "API 33 미만이라 용도를 고를 수 없습니다"
        return try {
            commandCount++
            vibrator.vibrate(build(), VibrationAttributes.createForUsage(usage))
            null
        } catch (e: Exception) {
            "${e.javaClass.simpleName}: ${e.message}"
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

    fun stop() {
        vibrator.cancel()
        if (Build.VERSION.SDK_INT >= 31 && (report.vibratorIds?.size ?: 0) >= 2) runCatching { manager?.cancel() }
    }

    /** 진단 화면: 모터 하나만 울린다. */
    fun playOn(vibratorId: Int, effect: VibrationEffect): String? {
        if (Build.VERSION.SDK_INT < 33) return "API 33 미만"
        if (!AppSettings.current.enabled) return null
        return runCatching {
            manager!!.vibrate(CombinedVibration.startParallel().addVibrator(vibratorId, effect).combine(), vibrationAttributes())
            null
        }.getOrElse { "${it.javaClass.simpleName}: ${it.message}" }
    }

    companion object {
        private const val TAG = "SoundAliveHaptics"

        @androidx.annotation.RequiresApi(31)
        fun primitiveId(name: String): Int? = when (name) {
            "CLICK" -> VibrationEffect.Composition.PRIMITIVE_CLICK
            "TICK" -> VibrationEffect.Composition.PRIMITIVE_TICK
            "THUD" -> VibrationEffect.Composition.PRIMITIVE_THUD
            "LOW_TICK" -> VibrationEffect.Composition.PRIMITIVE_LOW_TICK
            "QUICK_RISE" -> VibrationEffect.Composition.PRIMITIVE_QUICK_RISE
            "SLOW_RISE" -> VibrationEffect.Composition.PRIMITIVE_SLOW_RISE
            "QUICK_FALL" -> VibrationEffect.Composition.PRIMITIVE_QUICK_FALL
            "SPIN" -> VibrationEffect.Composition.PRIMITIVE_SPIN
            else -> null
        }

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
