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

    /** 세기 제어가 없는 기기에서도 차이를 느낄 수 있는 길이 시험. 세기 제어가 되면 세기 상한도 적용한다. */
    fun onOff(ms: Long, hasAmplitudeControl: Boolean): VibrationEffect =
        if (hasAmplitudeControl) amplitude(1f, ms)
        else VibrationEffect.createOneShot(ms, VibrationEffect.DEFAULT_AMPLITUDE)

    /** 기기가 알려 준 제어점 최소 간격보다 짧게 잡지 않는다. */
    var minControlPointMs: Long = 1
    private fun d(ms: Long) = maxOf(ms, minControlPointMs)

    @RequiresApi(30)
    fun primitive(id: Int): VibrationEffect =
        VibrationEffect.startComposition().addPrimitive(id, cap().coerceAtLeast(0.05f)).compose()

    /** 주어진 주파수에서 일정한 세기로 약 400ms. getFrequencyProfile() 범위 안의 주파수만 넣는다. */
    @RequiresApi(36)
    fun frequency(hz: Float, level: Float = 0.8f): VibrationEffect {
        val a = (level * cap()).coerceIn(0f, 1f)
        return VibrationEffect.WaveformEnvelopeBuilder()
            .setInitialFrequencyHz(hz)
            .addControlPoint(a, hz, d(30))
            .addControlPoint(a, hz, d(370))
            .addControlPoint(0f, hz, d(30))
            .build()
    }

    /** 최저 → 최고 주파수로 2초 동안 훑기 */
    @RequiresApi(36)
    fun sweep(minHz: Float, maxHz: Float, maxControlPointMs: Long): VibrationEffect {
        val a = (0.7f * cap()).coerceIn(0f, 1f)
        val steps = 8
        val per = (2000L / steps).coerceAtMost(maxControlPointMs.takeIf { it > 0 } ?: 2000L)
        val b = VibrationEffect.WaveformEnvelopeBuilder().setInitialFrequencyHz(minHz)
        b.addControlPoint(a, minHz, d(30))
        for (i in 1..steps) {
            b.addControlPoint(a, minHz + (maxHz - minHz) * i / steps, d(per))
        }
        b.addControlPoint(0f, maxHz, d(30))
        return b.build()
    }

    /** 날카로움(0..1) 시험: BasicEnvelopeBuilder */
    @RequiresApi(36)
    fun sharpness(s: Float): VibrationEffect {
        val i = cap()
        return VibrationEffect.BasicEnvelopeBuilder()
            .setInitialSharpness(s)
            .addControlPoint(i, s, d(20))
            .addControlPoint(i, s, d(300))
            .addControlPoint(0f, s, d(40))
            .build()
    }

    // ---- 체감 시험 패턴(0.4.0) ----
    // 변환을 거치지 않고 모터에 바로 넣는 값이다. 여기서도 차이가 안 느껴지면 기기(모터·시스템 진동 세기 설정) 한계,
    // 여기서는 느껴지는데 앱 변환에서 안 느껴지면 변환 쪽 문제로 나눈다.

    private fun amp255(level: Float) = (level.coerceIn(0f, 1f) * cap() * 255).roundToInt().coerceIn(1, 255)

    /** 약·중·강 세기 파형: 각 [onMs] 켜고 [offMs] 쉬기, 두 번 반복 */
    fun steps(levels: List<Float>, onMs: Long = 150, offMs: Long = 450, repeats: Int = 2): VibrationEffect {
        val t = ArrayList<Long>(); val a = ArrayList<Int>()
        t.add(0); a.add(0)
        repeat(repeats) { levels.forEach { lv -> t.add(onMs); a.add(amp255(lv)); t.add(offMs); a.add(0) } }
        return VibrationEffect.createWaveform(t.toLongArray(), a.toIntArray(), -1)
    }

    /** 0에서 100%까지 [ms] 동안 20단계로 올리기. 처음 느껴지는 지점이 모터의 하한이다 */
    fun ramp(ms: Long = 4000): VibrationEffect {
        val n = 20
        val t = LongArray(n) { ms / n }
        val a = IntArray(n) { amp255((it + 1) / n.toFloat()) }
        return VibrationEffect.createWaveform(t, a, -1)
    }

    /** 같은 primitive를 약·중·강 scale로 [gapMs] 간격, 두 번 반복 */
    @RequiresApi(30)
    fun primitiveSteps(id: Int, levels: List<Float>, gapMs: Int = 450): VibrationEffect {
        val c = VibrationEffect.startComposition()
        var first = true
        repeat(2) { levels.forEach { lv -> c.addPrimitive(id, (lv * cap()).coerceIn(0.01f, 1f), if (first) 0 else gapMs); first = false } }
        return c.compose()
    }

    /** 여러 primitive를 번갈아(같은 세기) [gapMs] 간격, 두 번 반복 */
    @RequiresApi(30)
    fun alternate(ids: List<Int>, gapMs: Int = 450): VibrationEffect {
        val c = VibrationEffect.startComposition()
        var first = true
        repeat(2) { ids.forEach { id -> c.addPrimitive(id, cap().coerceAtLeast(0.05f), if (first) 0 else gapMs); first = false } }
        return c.compose()
    }

    /** 같은 primitive를 간격 300 → 150 → 80 → 40 → 20ms로 줄이며. 어디서부터 하나로 뭉치는지 본다 */
    @RequiresApi(30)
    fun spacing(id: Int): VibrationEffect {
        val c = VibrationEffect.startComposition()
        c.addPrimitive(id, cap().coerceAtLeast(0.05f), 0)
        listOf(300, 150, 80, 40, 20).forEach { g -> repeat(3) { c.addPrimitive(id, cap().coerceAtLeast(0.05f), g) } }
        return c.compose()
    }

    /** 소리 크기 0, -10, -20dB를 곡선으로 옮긴 세기(세기 파형). 0.3.0 곡선과 지금 곡선을 비교한다 */
    fun curveSteps(curve: app.soundalive.core.IntensityCurve): VibrationEffect = steps(listOf(-20f, -10f, 0f).map { curve.map(it) })

    // ---- 세기 표현 비교(0.4.2) ----
    // 변환과 같은 계산(StrengthEncoder)으로 약·중·강을 만든다. 손으로 가장 잘 구분되는 줄을 변환 설정의 '세기 표현'으로 고른다.

    val COMPARE_LEVELS = listOf(0.3f, 0.6f, 1f)

    /** (시작 시각 ms, 명령) 목록. 타격 약·중·강을 700ms 간격으로 두 번 */
    fun axisHits(axis: app.soundalive.core.StrengthAxis, kind: app.soundalive.core.PrimitiveKind = app.soundalive.core.PrimitiveKind.THUD): List<Pair<Long, app.soundalive.core.VibrationCommand>> {
        val enc = app.soundalive.core.StrengthEncoder(axis).also { it.cap = cap() }
        val out = ArrayList<Pair<Long, app.soundalive.core.VibrationCommand>>()
        var t = 0L
        repeat(2) { COMPARE_LEVELS.forEach { lv -> enc.hit(kind, lv)?.let { out += t to it }; t += 700 } }
        return out
    }

    /** 이어지는 진동 약·중·강: 각 900ms 켜고 400ms 쉬기 */
    fun axisContinuous(axis: app.soundalive.core.StrengthAxis): List<Pair<Long, app.soundalive.core.VibrationCommand>> {
        val out = ArrayList<Pair<Long, app.soundalive.core.VibrationCommand>>()
        var t = 0L
        COMPARE_LEVELS.forEach { lv ->
            val enc = app.soundalive.core.StrengthEncoder(axis).also { it.cap = cap() }
            val amp = (lv * cap() * 255).roundToInt().coerceIn(1, 255)
            enc.encode(app.soundalive.core.VibrationCommand.Waveform(longArrayOf(900), intArrayOf(amp)), t)?.let { out += t to it }
            t += 1300
        }
        return out
    }

    // ---- 음높이로 구분 강약(0.4.5) ----
    // 소리를 새로 내지 않고, 변환과 같은 계산(PitchPlanner)으로 약·중·강 펄스만 모터에 넣는다.

    /** 약·중·강 = 소리 크기 -36/-21/-6dBFS(반응 범위 42dB 기준 0.29/0.64/1.0) */
    val PITCH_LEVELS_DB = listOf(-36f, -21f, -6f)

    /** 한 단계: (진폭 0..255, 펄스 길이 ms). [v044]면 0.4.4 계산(진폭만 비례, 길이 고정) */
    fun pitchPulse(hz: Float, db: Float, v044: Boolean): Pair<Int, Int> {
        val st = AppSettings.current.hapticSettings()
        val cap = cap()
        val period = app.soundalive.core.PitchPlanner.periodFor(app.soundalive.core.PitchPlanner.position(hz))
        val loud = app.soundalive.core.PitchPlanner.loudnessTarget(db, st)
        return if (v044) app.soundalive.core.DirectPlanner.toAmp(loud * cap) to app.soundalive.core.PitchPlanner.pulseLengthMs044(period)
        else {
            val s = app.soundalive.core.PitchPlanner.strengthOf(loud)
            app.soundalive.core.DirectPlanner.toAmp(app.soundalive.core.PitchPlanner.amplitudeOf(s, cap)) to app.soundalive.core.PitchPlanner.pulseLengthMs(period, s)
        }
    }

    /** 약·중·강을 1.5초씩, 사이 0.8초 쉼. [hz]의 펄스 간격으로 */
    fun pitchStrength(hz: Float, v044: Boolean): List<Pair<Long, app.soundalive.core.VibrationCommand>> {
        val period = app.soundalive.core.PitchPlanner.periodFor(app.soundalive.core.PitchPlanner.position(hz))
        var t = 0L
        return PITCH_LEVELS_DB.map { db ->
            val (amp, on) = pitchPulse(hz, db, v044)
            val item = t to app.soundalive.core.PitchPlanner.pulseTrain(period, on, amp, 1500)
            t += 2300
            item
        }
    }

    fun supportsFrequencyTests(r: VibratorReport) =
        Build.VERSION.SDK_INT >= 36 && r.envelopeSupported && r.frequency != null
}
