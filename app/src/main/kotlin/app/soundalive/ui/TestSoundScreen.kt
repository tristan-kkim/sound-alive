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
                    ModeChoice.FREQUENCY -> report.envelopeSupported && report.frequency != null
                    ModeChoice.DEVICE_ENGINE -> app.soundalive.capture.DeviceHapticEngine.isAvailable()
                    ModeChoice.AMPLITUDE -> report.hasAmplitudeControl
                    else -> true
                }
                FilterChip(selected = s.mode == m, enabled = enabled, onClick = { AppSettings.update { it.copy(mode = m) } }, label = { Text(m.label) })
            }
        }
        Note("지금 쓰는 방식: ${AppSettings.resolveMode(report).name}. 주파수(실험)는 이어지는 진동도 음높이에 맞춘 주파수로 냅니다.")
        ToggleRow("효과음 위주(배경음악 줄이기)", s.effectsOnly) { v -> AppSettings.update { it.copy(effectsOnly = v) } }
        if (s.effectsOnly) {
            LabeledSlider("음악 거르기 ${"%.0f".format(s.effectsThresholdDb)} dB", s.effectsThresholdDb, 1f..15f) { v -> AppSettings.update { it.copy(effectsThresholdDb = v) } }
            Note("계속 깔리는 소리(배경음악, 긴 환경음)는 0.5초쯤 지나면 줄어들고, 그 위로 갑자기 솟는 소리에 반응합니다. 값을 올리면 음악에 덜 반응하지만 작은 효과음도 놓칩니다. 음악 속 북소리처럼 순간적인 소리는 완전히 거르지 못합니다.")
        }
        Note("세기 표현(진단 화면 '세기 표현 비교'에서 약·중·강이 가장 잘 구분된 것을 고릅니다)")
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            app.soundalive.core.StrengthAxis.entries.forEach { a ->
                FilterChip(selected = s.strengthAxis == a, onClick = { AppSettings.update { it.copy(strengthAxis = a) } }, label = { Text(a.label) })
            }
        }
        Note(s.strengthAxis.description + " 대역 분담 방식(게임·음악 프리셋, 자동)에만 적용됩니다. primitive 종류·혼합은 대역별 타격 종류(저음 THUD, 중·고음 CLICK·TICK) 대신 세기로 종류를 고릅니다.")
        Note("세기 곡선(대역 분담 방식)")
        ToggleRow("체감 곡선(끄면 0.3.0의 dB 1:1)", s.perceptualCurve) { v -> AppSettings.update { it.copy(perceptualCurve = v) } }
        if (s.perceptualCurve) {
            LabeledSlider("최저 세기 ${(s.floor * 100).roundToInt()}%", s.floor, 0f..0.6f) { v -> AppSettings.update { it.copy(floor = v) } }
            LabeledSlider("차이 강조 ×${"%.1f".format(s.contrast)}", s.contrast, 0.5f..3f) { v -> AppSettings.update { it.copy(contrast = v) } }
            Note("최저 세기: 진동이 나면 적어도 이만큼(세기 상한 기준). 모터가 아주 약한 세기를 못 느끼게 하는 것을 막습니다. 진단 화면의 '0→100% 천천히'에서 처음 느껴지는 세기에 맞추면 좋습니다. 차이 강조: ×2면 소리 크기 차이를 두 배로 과장합니다(30dB 범위를 15dB로).")
        }
        LabeledSlider("타격 뒤 쉬기 ${s.hitGapMs}ms", s.hitGapMs.toFloat(), 0f..120f, steps = 11) { v -> AppSettings.update { it.copy(hitGapMs = (v / 10).roundToInt() * 10) } }
        Note("타격(THUD·CLICK·TICK) 뒤 이 시간만큼 이어지는 진동을 쉬어 타격이 묻히지 않게 합니다.")
        LabeledSlider("엔진·배기음 감도 ${(s.rumble * 100).roundToInt()}%", s.rumble, 0f..2f) { v -> AppSettings.update { it.copy(rumble = v) } }
        Note("대역 분담 방식에서 계속 이어지는 낮은 소리(엔진, 배기음)를 따라갑니다. 엔진이 커지면 세지고, 폭발 하나하나의 출렁임을 2배로 넓혀 떨림이 느껴지게 합니다. 효과음 위주에서도 거친 소리(배기음처럼 크기가 빠르게 출렁이는 소리)는 통과하고, 매끈한 배경음악은 걸러집니다. 0%면 끕니다.")
        ToggleRow("음높이에 따라 질감 바꾸기", s.pitchTexture) { v -> AppSettings.update { it.copy(pitchTexture = v) } }
        Note("낮은 소리는 매끈하게, 중간은 출렁이게, 높은 소리는 잘게 떨리게. 엔벨로프·주파수 방식에서는 날카로움·주파수도 높아집니다.")
        ToggleRow("좌우 방향 패턴", s.spatial) { v -> AppSettings.update { it.copy(spatial = v) } }
        Note("한쪽으로 치우친 타격은 왼쪽 '강-약', 오른쪽 '약-강' 두 번 치기로 냅니다. 넓게 퍼진 주변음은 약하고 부드럽게 냅니다.")
        if ((report.vibratorIds?.size ?: 0) >= 2) {
            ToggleRow("모터 ${report.vibratorIds!!.size}개를 좌우로 나눠 쓰기", s.splitMotors) { v -> AppSettings.update { it.copy(splitMotors = v) } }
            ToggleRow("모터 좌우 바꾸기", s.swapMotors) { v -> AppSettings.update { it.copy(swapMotors = v) } }
        }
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
fun ToggleRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
private fun LabeledSlider(label: String, value: Float, range: ClosedFloatingPointRange<Float>, steps: Int = 0, onChange: (Float) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.width(140.dp))
        Slider(value = value, onValueChange = onChange, valueRange = range, steps = steps, modifier = Modifier.weight(1f))
    }
}
