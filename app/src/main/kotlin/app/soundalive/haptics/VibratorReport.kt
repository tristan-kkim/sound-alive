package app.soundalive.haptics

import android.annotation.SuppressLint
import android.content.Context
import android.media.audiofx.HapticGenerator
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.Settings

/** 기기가 직접 알려 주는 진동 모터 정보. 모든 값은 런타임에 읽고, 기종을 가정하지 않는다. */
data class VibratorReport(
    val manufacturer: String,
    val model: String,
    val device: String,
    val androidRelease: String,
    val sdkInt: Int,
    val hasVibrator: Boolean,
    val hasAmplitudeControl: Boolean,
    val vibratorIds: List<Int>?,
    /** API 34+. 모르면 NaN. */
    val resonantFrequencyHz: Float?,
    val qFactor: Float?,
    /** API 36+ */
    val envelopeSupported: Boolean,
    val envelopeMaxSize: Int?,
    val envelopeMinControlPointMs: Long?,
    val envelopeMaxControlPointMs: Long?,
    val envelopeMaxDurationMs: Long?,
    val frequency: FrequencyInfo?,
    /** API 30+. 이름 → 지원 여부 */
    val primitives: Map<String, Boolean>?,
    val effects: Map<String, String>?,
    /** API 31+ */
    val hapticGeneratorAvailable: Boolean?,
    val touchFeedbackEnabled: Boolean?,
    /** 읽다가 실패한 항목(실기기에서 처음 도는 API 36 경로 등). 앱이 죽지 않고 화면에 보여 준다. */
    val probeErrors: List<String> = emptyList(),
    /** 모터가 여럿일 때 모터별 세기 제어·공진 주파수 */
    val motorDetails: List<String> = emptyList(),
    /** 기기가 알려 준 primitive 길이(ms, API 31+). 대역 분담 방식이 primitive끼리·파형과 겹치지 않게 쓴다. */
    val primitiveDurationsMs: Map<String, Int> = emptyMap(),
    /** Vibrator.areAllPrimitivesSupported(THUD, CLICK, TICK, LOW_TICK) 결과(API 31+) */
    val allHitPrimitivesApi: Boolean? = null,
) {
    data class FrequencyInfo(
        val minHz: Float,
        val maxHz: Float,
        val maxAccelerationGs: Float,
        /** (Hz, G) 몇 개를 고른 표본 */
        val samples: List<Pair<Float, Float>>,
        /** 최대 가속도의 30% 이상을 낼 수 있는 범위(음높이 → 주파수에 쓴다). 못 구하면 전체 범위. */
        val usableMinHz: Float = minHz,
        val usableMaxHz: Float = maxHz,
    )

    fun toText(screen: String? = null): String = buildString {
        appendLine("sound-alive 진단")
        appendLine("기기: $manufacturer $model ($device)")
        appendLine("Android $androidRelease (API $sdkInt)")
        screen?.let { appendLine("화면: $it") }
        appendLine("진동 모터 있음: $hasVibrator")
        appendLine("세기(진폭) 제어: $hasAmplitudeControl")
        appendLine("모터 수: ${vibratorIds?.size?.toString() ?: "확인 불가(API 31 미만)"} (ID: ${vibratorIds?.joinToString() ?: "-"})")
        motorDetails.forEach { appendLine("  $it") }
        appendLine("공진 주파수: ${fmtHz(resonantFrequencyHz, 34)}")
        appendLine("Q 값: ${fmtNum(qFactor, 34)}")
        appendLine("엔벨로프 효과: ${if (sdkInt >= 36) envelopeSupported.toString() else "API 36 미만이라 없음"}")
        if (envelopeSupported) {
            appendLine("  제어점 최대 ${envelopeMaxSize}개, 제어점 간격 ${envelopeMinControlPointMs}~${envelopeMaxControlPointMs}ms, 최대 길이 ${envelopeMaxDurationMs}ms")
        }
        if (frequency != null) {
            appendLine("주파수 제어: %.0f~%.0f Hz, 최대 가속도 %.2f G, 쓸 범위 %.0f~%.0f Hz".format(frequency.minHz, frequency.maxHz, frequency.maxAccelerationGs, frequency.usableMinHz, frequency.usableMaxHz))
            frequency.samples.forEach { (hz, g) -> appendLine("  %.0f Hz → %.2f G".format(hz, g)) }
        } else {
            appendLine("주파수 제어: ${if (sdkInt >= 36) "없음(getFrequencyProfile()이 null)" else "API 36 미만이라 확인 불가"}")
        }
        appendLine("기본 효과(primitive): ${primitives?.entries?.joinToString { "${it.key}=${if (it.value) "O" else "X"}" } ?: "API 30 미만"}")
        appendLine("primitive 길이: ${primitiveDurationsText()}")
        appendLine("THUD·CLICK·TICK·LOW_TICK 모두 지원: ${allHitPrimitivesSupported()?.toString() ?: "API 31 미만"}")
        appendLine("미리 정의된 효과: ${effects?.entries?.joinToString { "${it.key}=${it.value}" } ?: "-"}")
        appendLine("HapticGenerator: ${hapticGeneratorAvailable?.toString() ?: "API 31 미만"}")
        appendLine("터치 진동 설정: ${touchFeedbackEnabled?.toString() ?: "알 수 없음"}")
        probeErrors.forEach { appendLine("읽기 오류: $it") }
    }

    fun primitiveDurationsText(): String =
        if (primitiveDurationsMs.isEmpty()) (if (sdkInt >= 31) "기기가 알려 주지 않음(0ms)" else "API 31 미만")
        else primitiveDurationsMs.entries.joinToString { "${it.key} ${it.value}ms" }

    /** areAllPrimitivesSupported(THUD, CLICK, TICK, LOW_TICK)와 같은 값 */
    fun allHitPrimitivesSupported(): Boolean? = allHitPrimitivesApi ?:
        primitives?.let { p -> listOf("THUD", "CLICK", "TICK", "LOW_TICK").all { p[it] == true } }?.takeIf { sdkInt >= 31 }

    private fun fmtHz(v: Float?, api: Int) = when {
        v == null -> "API $api 미만이라 확인 불가"
        v.isNaN() -> "알 수 없음(NaN)"
        else -> "%.1f Hz".format(v)
    }

    private fun fmtNum(v: Float?, api: Int) = when {
        v == null -> "API $api 미만이라 확인 불가"
        v.isNaN() -> "알 수 없음(NaN)"
        else -> "%.2f".format(v)
    }

    companion object {
        /**
         * 시스템 진동 세기 설정(AOSP 키). 이 앱의 진동은 용도 MEDIA라 '미디어' 세기가 곱해진다.
         * 숨은 키라 제조사·버전에 따라 읽히지 않을 수 있다. 0 = 끔, 1 = 약, 2 = 중, 3 = 강.
         */
        fun systemIntensities(context: Context): List<Pair<String, String>> = listOf(
            "media_vibration_intensity" to "시스템 진동 세기: 미디어",
            "haptic_feedback_intensity" to "시스템 진동 세기: 터치",
            "notification_vibration_intensity" to "시스템 진동 세기: 알림",
            "ring_vibration_intensity" to "시스템 진동 세기: 전화",
            "alarm_vibration_intensity" to "시스템 진동 세기: 알람",
        ).map { (key, label) ->
            // 읽지 못한 이유(키 없음 / 권한)를 그대로 보여 준다. 제조사 고유 키는 추측해서 읽지 않는다.
            val raw = runCatching { android.provider.Settings.System.getString(context.contentResolver, key) }
            val v = raw.getOrNull()?.toIntOrNull()
            label to when {
                raw.isFailure -> "읽을 수 없음(${raw.exceptionOrNull()?.javaClass?.simpleName}) — 기기 설정에서 확인"
                raw.getOrNull() == null -> "값 없음(이 기기에 키 $key 없음) — 기기 설정에서 확인"
                v == 0 -> "0 (끔)"
                v == 1 -> "1 (약)"
                v == 2 -> "2 (중)"
                v == 3 -> "3 (강)"
                else -> raw.getOrNull()!!
            }
        }

        fun vibrator(context: Context): Vibrator =
            if (Build.VERSION.SDK_INT >= 31) {
                context.getSystemService(VibratorManager::class.java).defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                context.getSystemService(Vibrator::class.java)
            }

        // 목록의 상수는 모두 해당 API 레벨 확인 뒤에만 넣는다. lint는 IntArray로 넘기는 것을 따라오지 못한다.
        @SuppressLint("WrongConstant")
        fun read(context: Context): VibratorReport {
            val v = vibrator(context)
            val sdk = Build.VERSION.SDK_INT
            val ids = if (Build.VERSION.SDK_INT >= 31) context.getSystemService(VibratorManager::class.java).vibratorIds.toList() else null
            val details = if (Build.VERSION.SDK_INT >= 31 && ids != null && ids.size >= 2) runCatching {
                val vm = context.getSystemService(VibratorManager::class.java)
                ids.map { id ->
                    val m = vm.getVibrator(id)
                    val res = if (Build.VERSION.SDK_INT >= 34) m.resonantFrequency.let { if (it.isNaN()) "?" else "%.0fHz".format(it) } else "-"
                    "모터 $id: 세기 제어 ${m.hasAmplitudeControl()}, 공진 $res"
                }
            }.getOrDefault(emptyList()) else emptyList()

            var envSupported = false
            var envMaxSize: Int? = null
            var envMinCp: Long? = null
            var envMaxCp: Long? = null
            var envMaxDur: Long? = null
            var freq: FrequencyInfo? = null
            val errors = mutableListOf<String>()
            if (Build.VERSION.SDK_INT >= 36) try {
                envSupported = v.areEnvelopeEffectsSupported()
                val info = v.envelopeEffectInfo
                envMaxSize = info.maxSize
                envMinCp = info.minControlPointDurationMillis
                envMaxCp = info.maxControlPointDurationMillis
                envMaxDur = info.maxDurationMillis
                v.frequencyProfile?.let { p ->
                    val arr = p.frequenciesOutputAcceleration
                    val all = (0 until arr.size()).map { arr.keyAt(it).toFloat() to arr.valueAt(it) }
                    val step = maxOf(1, all.size / 12)
                    val usable = runCatching { p.getFrequencyRange(p.maxOutputAccelerationGs * 0.3f) }.getOrNull()
                    freq = FrequencyInfo(
                        p.minFrequencyHz, p.maxFrequencyHz, p.maxOutputAccelerationGs, all.filterIndexed { i, _ -> i % step == 0 },
                        usableMinHz = usable?.lower ?: p.minFrequencyHz,
                        usableMaxHz = usable?.upper ?: p.maxFrequencyHz,
                    )
                }
            } catch (e: Exception) {
                errors += "엔벨로프·주파수 정보: ${e.javaClass.simpleName}: ${e.message}"
            }

            val prims = if (Build.VERSION.SDK_INT >= 30) runCatching {
                val list = buildList {
                    add("CLICK" to VibrationEffect.Composition.PRIMITIVE_CLICK)
                    add("TICK" to VibrationEffect.Composition.PRIMITIVE_TICK)
                    add("QUICK_RISE" to VibrationEffect.Composition.PRIMITIVE_QUICK_RISE)
                    add("SLOW_RISE" to VibrationEffect.Composition.PRIMITIVE_SLOW_RISE)
                    add("QUICK_FALL" to VibrationEffect.Composition.PRIMITIVE_QUICK_FALL)
                    if (Build.VERSION.SDK_INT >= 31) {
                        add("THUD" to VibrationEffect.Composition.PRIMITIVE_THUD)
                        add("SPIN" to VibrationEffect.Composition.PRIMITIVE_SPIN)
                        add("LOW_TICK" to VibrationEffect.Composition.PRIMITIVE_LOW_TICK)
                    }
                }
                val ok = v.arePrimitivesSupported(*list.map { it.second }.toIntArray())
                list.mapIndexed { i, p -> p.first to ok[i] }.toMap()
            }.onFailure { errors += "primitive: ${it.message}" }.getOrNull() else null

            val effects = if (Build.VERSION.SDK_INT >= 30) runCatching {
                val list = listOf(
                    "CLICK" to VibrationEffect.EFFECT_CLICK,
                    "DOUBLE_CLICK" to VibrationEffect.EFFECT_DOUBLE_CLICK,
                    "HEAVY_CLICK" to VibrationEffect.EFFECT_HEAVY_CLICK,
                    "TICK" to VibrationEffect.EFFECT_TICK,
                )
                val r = v.areEffectsSupported(*list.map { it.second }.toIntArray())
                list.mapIndexed { i, e ->
                    e.first to when (r[i]) {
                        Vibrator.VIBRATION_EFFECT_SUPPORT_YES -> "O"
                        Vibrator.VIBRATION_EFFECT_SUPPORT_NO -> "X"
                        else -> "?"
                    }
                }.toMap()
            }.onFailure { errors += "effects: ${it.message}" }.getOrNull() else null

            val durations: Map<String, Int> = if (Build.VERSION.SDK_INT >= 31) runCatching {
                val names = listOf("THUD", "CLICK", "TICK", "LOW_TICK")
                val ids = names.map { HapticOutput.primitiveId(it)!! }.toIntArray()
                val d = v.getPrimitiveDurations(*ids)
                names.indices.filter { d[it] > 0 }.associate { names[it] to d[it] }
            }.getOrDefault(emptyMap()) else emptyMap()

            val allHit: Boolean? = if (Build.VERSION.SDK_INT >= 31) runCatching {
                v.areAllPrimitivesSupported(
                    VibrationEffect.Composition.PRIMITIVE_THUD, VibrationEffect.Composition.PRIMITIVE_CLICK,
                    VibrationEffect.Composition.PRIMITIVE_TICK, VibrationEffect.Composition.PRIMITIVE_LOW_TICK,
                )
            }.getOrNull() else null

            val touch = runCatching {
                @Suppress("DEPRECATION")
                Settings.System.getInt(context.contentResolver, Settings.System.HAPTIC_FEEDBACK_ENABLED) != 0
            }.getOrNull()

            return VibratorReport(
                manufacturer = Build.MANUFACTURER,
                model = Build.MODEL,
                device = Build.DEVICE,
                androidRelease = Build.VERSION.RELEASE,
                sdkInt = sdk,
                hasVibrator = v.hasVibrator(),
                hasAmplitudeControl = v.hasAmplitudeControl(),
                vibratorIds = ids,
                resonantFrequencyHz = if (Build.VERSION.SDK_INT >= 34) v.resonantFrequency else null,
                qFactor = if (Build.VERSION.SDK_INT >= 34) v.qFactor else null,
                envelopeSupported = envSupported,
                envelopeMaxSize = envMaxSize,
                envelopeMinControlPointMs = envMinCp,
                envelopeMaxControlPointMs = envMaxCp,
                envelopeMaxDurationMs = envMaxDur,
                frequency = freq,
                primitives = prims,
                effects = effects,
                hapticGeneratorAvailable = if (Build.VERSION.SDK_INT >= 31) HapticGenerator.isAvailable() else null,
                touchFeedbackEnabled = touch,
                probeErrors = errors,
                primitiveDurationsMs = durations,
                motorDetails = details,
                allHitPrimitivesApi = allHit,
            )
        }
    }
}
