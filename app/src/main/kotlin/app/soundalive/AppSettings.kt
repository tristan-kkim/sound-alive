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
    AMPLITUDE("세기 제어"),
    ON_OFF("켜기/끄기"),
    ENVELOPE("엔벨로프(Android 16+)"),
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
) {
    fun hapticSettings() = HapticSettings(
        intensity = if (enabled) intensity else 0f,
        bassWeight = bassWeight,
        transientWeight = transientWeight,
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
            ?.apply()
    }

    fun resolveMode(caps: app.soundalive.haptics.VibratorReport): HapticMode = when (current.mode) {
        ModeChoice.AMPLITUDE -> HapticMode.AMPLITUDE
        ModeChoice.ON_OFF -> HapticMode.ON_OFF
        ModeChoice.ENVELOPE -> if (caps.envelopeSupported) HapticMode.ENVELOPE else HapticMode.AMPLITUDE
        ModeChoice.AUTO -> when {
            caps.envelopeSupported -> HapticMode.ENVELOPE
            caps.hasAmplitudeControl -> HapticMode.AMPLITUDE
            else -> HapticMode.ON_OFF
        }
    }
}
