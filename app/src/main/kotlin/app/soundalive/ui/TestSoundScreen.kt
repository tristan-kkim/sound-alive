package app.soundalive.ui

import android.os.Build
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.soundalive.AppSettings
import app.soundalive.ModeChoice
import app.soundalive.capture.CaptureState
import app.soundalive.core.TestSound
import app.soundalive.haptics.VibratorReport
import app.soundalive.playback.TestSoundPlayer
import kotlin.math.roundToInt

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TestSoundScreen(report: VibratorReport, player: TestSoundPlayer, wide: Boolean) {
    val st by player.state.collectAsStateWithLifecycle()
    val settings by AppSettings.state.collectAsStateWithLifecycle()
    val capture by CaptureState.state.collectAsStateWithLifecycle()
    var mute by rememberSaveable { mutableStateOf(false) }
    var useGenerator by rememberSaveable { mutableStateOf(false) }
    var blockCapture by rememberSaveable { mutableStateOf(false) }
    val generatorOk = Build.VERSION.SDK_INT >= 31 && report.hapticGeneratorAvailable == true

    AdaptiveColumns(
        wide,
        left = {
            Section("시험용 소리") {
                Note("앱이 직접 합성한 소리입니다. 소리와 함께, 같은 소리를 변환한 진동이 납니다.")
                if (capture.running) Note("실시간 캡처 중에는 시험 소리를 캡처 서비스가 받아서 진동으로 바꿉니다(캡처 경로 시험).")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TestSound.entries.forEach { s ->
                        Button(onClick = {
                            player.play(s, mute, if (useGenerator) TestSoundPlayer.Engine.HAPTIC_GENERATOR else TestSoundPlayer.Engine.OURS, blockCapture)
                        }) { Text(s.label) }
                    }
                }
                OutlinedButton(onClick = { player.stop() }) { Text("멈춤") }
                TestSound.entries.forEach { Note("${it.label}: ${it.description}") }
            }
            Section("재생 상태") {
                KeyValue("재생 중", st.playing?.label ?: "-")
                KeyValue("변환", if (st.engine == TestSoundPlayer.Engine.OURS) "sound-alive 변환 (${AppSettings.resolveMode(report).name})" else "HapticGenerator")
                Meter("진동 세기", st.amplitude)
                st.message?.let { Note(it) }
            }
        },
        right = {
            Section("재생 방법") {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("소리 끄고 진동만", Modifier.weight(1f))
                    Switch(checked = mute, onCheckedChange = { mute = it })
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("HapticGenerator로 비교", Modifier.weight(1f))
                    Switch(checked = useGenerator && generatorOk, enabled = generatorOk, onCheckedChange = { useGenerator = it })
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("캡처를 막고 재생(막힘 알림 시험)", Modifier.weight(1f))
                    Switch(checked = blockCapture, onCheckedChange = { blockCapture = it })
                }
                Note("켜면 게임이 캡처를 막아 둔 것과 같은 정책(ALLOW_CAPTURE_BY_NONE)으로 재생합니다. 실시간 캡처를 켠 채 재생하면 캡처 화면에 '캡처가 막힌 것 같음'이 떠야 합니다.")
                if (!generatorOk) Note("이 기기는 HapticGenerator를 지원하지 않습니다(API 31+, 오디오 결합 햅틱 필요).")
            }
            ConversionSettings(report)
        },
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ConversionSettings(report: VibratorReport) {
    val s by AppSettings.state.collectAsStateWithLifecycle()
    Section("변환 설정") {
        Note("진동 방식")
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ModeChoice.entries.forEach { m ->
                val enabled = when (m) {
                    ModeChoice.ENVELOPE -> report.envelopeSupported
                    ModeChoice.AMPLITUDE -> report.hasAmplitudeControl
                    else -> true
                }
                FilterChip(selected = s.mode == m, enabled = enabled, onClick = { AppSettings.update { it.copy(mode = m) } }, label = { Text(m.label) })
            }
        }
        Note("지금 쓰는 방식: ${AppSettings.resolveMode(report).name}")
        LabeledSlider("감도 ${"%+.0f".format(s.gainDb)} dB", s.gainDb, -12f..24f) { v -> AppSettings.update { it.copy(gainDb = v) } }
        LabeledSlider("저음 비중 ${(s.bassWeight * 100).roundToInt()}%", s.bassWeight, 0f..2f) { v -> AppSettings.update { it.copy(bassWeight = v) } }
        LabeledSlider("충격 비중 ${(s.transientWeight * 100).roundToInt()}%", s.transientWeight, 0f..2f) { v -> AppSettings.update { it.copy(transientWeight = v) } }
        LabeledSlider("갱신 간격 ${s.chunkMs}ms", s.chunkMs.toFloat(), 10f..80f, steps = 6) { v ->
            AppSettings.update { it.copy(chunkMs = (v / 10).roundToInt() * 10) }
        }
        Note("갱신 간격이 짧을수록 지연이 줄지만 vibrate() 호출이 잦아집니다. 기기에서 끊기면 늘려 봅니다.")
    }
}

@Composable
private fun LabeledSlider(label: String, value: Float, range: ClosedFloatingPointRange<Float>, steps: Int = 0, onChange: (Float) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.width(140.dp))
        Slider(value = value, onValueChange = onChange, valueRange = range, steps = steps, modifier = Modifier.weight(1f))
    }
}
