package app.soundalive

import android.content.Context
import android.content.SharedPreferences
import app.soundalive.core.HapticMode
import app.soundalive.core.HapticSettings
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** 진동 방식 선택. AUTO는 기기가 지원하는 것 중 가장 풍부한 방식을 고른다. */
enum class ModeChoice(val label: String) {
    AUTO("자동"),
    DIRECT("소리 크기 그대로"),
    PITCH("음높이로 구분"),
    BANDS("대역 분담"),
    DEVICE_ENGINE("기기 햅틱 엔진"),
    AMPLITUDE("세기 제어"),
    ON_OFF("켜기/끄기"),
    ENVELOPE("엔벨로프(Android 16+)"),
    FREQUENCY("주파수(실험, Android 16+)"),
}

data class UserSettings(
    /** 진동 전체 켜기/끄기. 끄면 어떤 진동도 내지 않는다. */
    val enabled: Boolean = true,
    /** 세기 상한 0..1. 1이 모터의 정상 최대(진폭 255). */
    val intensity: Float = 0.7f,
    /** 감도(dB). 작은 소리를 얼마나 끌어올릴지. */
    val gainDb: Float = 0f,
    val mode: ModeChoice = ModeChoice.AUTO,
    /** vibrate() 갱신 간격(ms). 10ms 구간 몇 개를 묶을지 정한다. */
    val chunkMs: Int = 30,
    val bassWeight: Float = 1f,
    val transientWeight: Float = 1f,
    /** 효과음 위주(계속 깔리는 배경음악·환경음에는 덜 반응) */
    val effectsOnly: Boolean = true,
    /** 효과음으로 보기 시작하는 "배경보다 솟은 정도"(dB). 클수록 음악에 덜 반응 */
    val effectsThresholdDb: Float = 5f,
    /** 음높이에 따라 질감을 바꾼다 */
    val pitchTexture: Boolean = true,
    /** 좌우·퍼짐에 따라 패턴을 바꾼다 */
    val spatial: Boolean = true,
    /** 모터가 둘 이상일 때 좌우로 나눠 울린다 */
    val splitMotors: Boolean = true,
    /** 두 모터의 좌우를 바꾼다(어느 쪽이 왼쪽인지 기기가 알려 주지 않는다) */
    val swapMotors: Boolean = false,
    /** 다른 앱 위에 떠 있는 켜기/끄기 버튼 */
    val overlay: Boolean = false,
    /** 기기 햅틱 엔진 방식에서 다시 내보내는 소리 크기(0..0.5). 작을수록 이중으로 들리는 소리가 작다. */
    val engineVolume: Float = 0.1f,
    /** 엔진·지속 저음 감도(0..2). 대역 분담 방식에서 엔진·배기음의 크기 변화와 떨림을 옮기는 정도 */
    val rumble: Float = 1f,
    /** 세기 곡선: true면 체감 곡선(바닥값 + dB 고르게), false면 0.3.0의 dB 1:1 */
    val perceptualCurve: Boolean = true,
    /** 최저 세기(바닥값, 0..0.6) */
    val floor: Float = 0.25f,
    /** 세기 차이 강조(0.5..3) */
    val contrast: Float = 1f,
    /** 타격 뒤 쉬는 시간(ms) */
    val hitGapMs: Int = 30,
    /** 세기 표현(0.4.2): 진폭·길이·펄스 수·종류·혼합 */
    val strengthAxis: app.soundalive.core.StrengthAxis = app.soundalive.core.StrengthAxis.AMPLITUDE,
    /** 소리 크기 그대로: 반응 범위(dB). 상한(-6dBFS)에서 이만큼 아래 소리까지 진동한다 */
    val directRangeDb: Float = 42f,
) {
    fun hapticSettings() = HapticSettings(
        intensity = if (enabled) intensity else 0f,
        bassWeight = bassWeight,
        transientWeight = transientWeight,
        effectsOnly = effectsOnly,
        pitchTexture = pitchTexture,
        spatial = spatial,
        rumble = rumble,
        curve = app.soundalive.core.IntensityCurve(
            if (perceptualCurve) app.soundalive.core.IntensityCurve.Kind.PERCEPTUAL else app.soundalive.core.IntensityCurve.Kind.LINEAR_DB,
            floor, contrast,
        ),
        hitGapMs = hitGapMs,
        strengthAxis = strengthAxis,
        directRangeDb = directRangeDb,
    )
}

/**
 * 앱 전체가 함께 보는 설정. 화면(접기/펼치기로 다시 만들어진다)과 캡처 서비스가 같은 값을 본다.
 */
object AppSettings {
    private const val PREFS = "sound_alive"
    private var prefs: SharedPreferences? = null
    private val _state = MutableStateFlow(UserSettings())
    val state: StateFlow<UserSettings> = _state.asStateFlow()
    val current: UserSettings get() = _state.value

    fun init(context: Context) {
        if (prefs != null) return
        val p = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        prefs = p
        _state.value = UserSettings(
            enabled = p.getBoolean("enabled", true),
            intensity = p.getFloat("intensity", 0.7f).coerceIn(0f, 1f),
            gainDb = p.getFloat("gainDb", 0f),
            mode = runCatching { ModeChoice.valueOf(p.getString("mode", "AUTO")!!) }.getOrDefault(ModeChoice.AUTO),
            chunkMs = p.getInt("chunkMs", 30),
            bassWeight = p.getFloat("bassWeight", 1f),
            transientWeight = p.getFloat("transientWeight", 1f),
            effectsOnly = p.getBoolean("effectsOnly", true),
            effectsThresholdDb = p.getFloat("effectsThresholdDb", 5f),
            pitchTexture = p.getBoolean("pitchTexture", true),
            spatial = p.getBoolean("spatial", true),
            splitMotors = p.getBoolean("splitMotors", true),
            swapMotors = p.getBoolean("swapMotors", false),
            overlay = p.getBoolean("overlay", false),
            engineVolume = p.getFloat("engineVolume", 0.1f).coerceIn(0f, 0.5f),
            rumble = p.getFloat("rumble", 1f).coerceIn(0f, 2f),
            perceptualCurve = p.getBoolean("perceptualCurve", true),
            floor = p.getFloat("floor", 0.25f).coerceIn(0f, 0.6f),
            contrast = p.getFloat("contrast", 1f).coerceIn(0.5f, 3f),
            hitGapMs = p.getInt("hitGapMs", 30).coerceIn(0, 200),
            strengthAxis = runCatching { app.soundalive.core.StrengthAxis.valueOf(p.getString("strengthAxis", "AMPLITUDE")!!) }
                .getOrDefault(app.soundalive.core.StrengthAxis.AMPLITUDE),
            directRangeDb = p.getFloat("directRangeDb", 42f).coerceIn(12f, 72f),
        )
    }

    fun update(block: (UserSettings) -> UserSettings) {
        val s = block(_state.value).let { it.copy(intensity = it.intensity.coerceIn(0f, 1f)) }
        _state.value = s
        prefs?.edit()
            ?.putBoolean("enabled", s.enabled)
            ?.putFloat("intensity", s.intensity)
            ?.putFloat("gainDb", s.gainDb)
            ?.putString("mode", s.mode.name)
            ?.putInt("chunkMs", s.chunkMs)
            ?.putFloat("bassWeight", s.bassWeight)
            ?.putFloat("transientWeight", s.transientWeight)
            ?.putBoolean("effectsOnly", s.effectsOnly)
            ?.putFloat("effectsThresholdDb", s.effectsThresholdDb)
            ?.putBoolean("pitchTexture", s.pitchTexture)
            ?.putBoolean("spatial", s.spatial)
            ?.putBoolean("splitMotors", s.splitMotors)
            ?.putBoolean("swapMotors", s.swapMotors)
            ?.putBoolean("overlay", s.overlay)
            ?.putFloat("engineVolume", s.engineVolume)
            ?.putFloat("rumble", s.rumble)
            ?.putBoolean("perceptualCurve", s.perceptualCurve)
            ?.putFloat("floor", s.floor)
            ?.putFloat("contrast", s.contrast)
            ?.putInt("hitGapMs", s.hitGapMs)
            ?.putString("strengthAxis", s.strengthAxis.name)
            ?.putFloat("directRangeDb", s.directRangeDb)
            ?.apply()
    }

    // 자동(기본값)은 0.4.3부터 소리 크기 그대로. 사용자가 직접 고른 방식은 그대로 둔다.
    fun resolveMode(caps: app.soundalive.haptics.VibratorReport): HapticMode = when (current.mode) {
        ModeChoice.DIRECT -> HapticMode.DIRECT
        // 펄스 간격으로 음높이를 내므로 진폭 제어가 없는 모터에서도 그대로 쓴다
        ModeChoice.PITCH -> HapticMode.PITCH
        ModeChoice.AMPLITUDE -> HapticMode.AMPLITUDE
        // 기기 햅틱 엔진을 쓸 수 없을 때 진동은 대역 분담으로 낸다
        ModeChoice.BANDS, ModeChoice.DEVICE_ENGINE -> if (caps.hasAmplitudeControl) HapticMode.BANDS else HapticMode.ON_OFF
        ModeChoice.ON_OFF -> HapticMode.ON_OFF
        ModeChoice.ENVELOPE -> if (caps.envelopeSupported) HapticMode.ENVELOPE else HapticMode.AMPLITUDE
        ModeChoice.FREQUENCY -> when {
            caps.envelopeSupported && caps.frequency != null -> HapticMode.FREQUENCY
            caps.envelopeSupported -> HapticMode.ENVELOPE
            else -> HapticMode.AMPLITUDE
        }
        ModeChoice.AUTO -> HapticMode.DIRECT
    }

    /** 소리 크기 그대로: 실제 소리 크기 → 진동 세기. 세기 상한·감도는 그대로 둔다 */
    fun applyDirectPreset() = update { it.copy(mode = ModeChoice.DIRECT, enabled = true) }

    /** 음높이로 구분(0.4.4): 낮은음은 느린 펄스, 높은음은 빠른 펄스. 세기는 소리 크기. 세기 상한·감도·반응 범위는 그대로 */
    fun applyPitchPreset() = update { it.copy(mode = ModeChoice.PITCH, enabled = true) }

    /** 게임용: 효과음 위주, 대역 분담 */
    fun applyGamePreset() = update { it.copy(mode = ModeChoice.BANDS, effectsOnly = true, effectsThresholdDb = 5f, rumble = it.rumble.coerceAtLeast(1f), enabled = true) }

    /** 음악용: 계속 깔리는 소리에도 반응, 대역 분담 */
    fun applyMusicPreset() = update { it.copy(mode = ModeChoice.BANDS, effectsOnly = false, enabled = true) }

    fun primitiveDurations(caps: app.soundalive.haptics.VibratorReport): Map<app.soundalive.core.PrimitiveKind, Long> =
        app.soundalive.core.PrimitiveKind.entries.associateWith { k ->
            caps.primitiveDurationsMs[k.label]?.toLong()?.takeIf { it > 0 } ?: k.defaultDurationMs
        }
}
