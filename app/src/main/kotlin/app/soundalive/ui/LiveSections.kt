package app.soundalive.ui

import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.soundalive.AppSettings
import app.soundalive.ModeChoice
import app.soundalive.capture.CaptureUiState
import app.soundalive.capture.DeviceHapticEngine
import app.soundalive.haptics.HapticTrace
import app.soundalive.haptics.VibratorReport
import kotlin.math.roundToInt

/** 대역별 막대(EQ 미터)와 지금 나가는 진동. 소리와 진동이 맞는지 눈으로 맞춰 보는 용도. */
@Composable
fun EqSection(st: CaptureUiState) {
    val context = LocalContext.current
    Section("소리 대역과 진동(실시간)") {
        Row(Modifier.fillMaxWidth().height(120.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.Bottom) {
            Bar("저음\n~150Hz", st.bandBass, Modifier.weight(1f))
            Bar("중저음\n~600Hz", st.bandLowMid, Modifier.weight(1f))
            Bar("중음\n~2kHz", st.bandMid, Modifier.weight(1f))
            Bar("고음\n2kHz~", st.bandHigh, Modifier.weight(1f))
            Bar("진동\n세기", st.outputLevel.coerceAtLeast(st.amplitude), Modifier.weight(1f), MaterialTheme.colorScheme.tertiary)
        }
        KeyValue("지금 진동", if (st.outputKind.isEmpty()) "-" else "${st.outputKind} ${(st.outputLevel * 100).roundToInt()}%")
        KeyValue("최근 타격", if (st.recentHits.isEmpty()) "-" else st.recentHits.take(8).joinToString("  "))
        Meter("엔진·배기음으로 보는 정도", st.engineLike)
        Note("저음·중저음 크기가 빠르게 출렁이는 소리(엔진, 배기음)일수록 찹니다. 효과음 위주에서는 이 값만큼 엔진 진동을 통과시킵니다. 엔진 소리에 진동이 약하면 변환 설정의 '엔진·배기음 감도'를 올립니다.")
        Note("대역 분담 방식: 저음은 세기 파형, 저음이 솟으면 THUD, 중음이 솟으면 CLICK, 고음이 솟으면 TICK. 음악용(효과음 위주 끔)이면 이어지는 중·고음도 LOW_TICK·TICK 반복.")
        OutlinedButton(onClick = {
            val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, HapticTrace.csv())
            context.startActivity(Intent.createChooser(send, "최근 10초 기록 공유"))
        }) { Text("최근 10초 기록 공유(CSV)") }
        Note("기록: 10ms마다 대역별 크기(dB), 대역별 솟음, 변환 세기, Vibrator에 넘긴 명령. 시험 소리 재생 중에도 쌓입니다.")
    }
}

@Composable
private fun Bar(label: String, value: Float, modifier: Modifier, color: androidx.compose.ui.graphics.Color = MaterialTheme.colorScheme.primary) {
    Column(modifier.fillMaxHeight(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Bottom) {
        Box(
            Modifier.fillMaxWidth().weight(1f).clip(RoundedCornerShape(4.dp)).background(MaterialTheme.colorScheme.surfaceVariant),
            contentAlignment = Alignment.BottomCenter,
        ) {
            Box(Modifier.fillMaxWidth().fillMaxHeight(value.coerceIn(0f, 1f)).background(color))
        }
        Text(label, style = MaterialTheme.typography.labelSmall, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 2.dp))
    }
}

/** 방식·프리셋·효과음 위주를 캡처 화면에서 바로 바꾼다. 캡처 중에도 바로 반영된다. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun QuickModeSection(report: VibratorReport, st: CaptureUiState) {
    val s by AppSettings.state.collectAsStateWithLifecycle()
    val engineOk = DeviceHapticEngine.isAvailable()
    Section("방식") {
        val direct = AppSettings.resolveMode(report) == app.soundalive.core.HapticMode.DIRECT && !st.engineActive
        Button(onClick = { AppSettings.applyDirectPreset() }, modifier = Modifier.fillMaxWidth()) {
            Text(if (direct) "소리 크기 그대로 사용 중" else "소리 크기 그대로 쓰기(권장)")
        }
        Note("실제 소리 크기가 진동 세기가 됩니다. 같은 소리가 작아지면 약하게, 커지면 세게, 소리가 멎으면 바로 멈춥니다. 자동(기본값)도 이 방식입니다.")
        val pitchOn = AppSettings.resolveMode(report) == app.soundalive.core.HapticMode.PITCH && !st.engineActive
        OutlinedButton(onClick = { AppSettings.applyPitchPreset() }, modifier = Modifier.fillMaxWidth()) {
            Text(if (pitchOn) "음높이로 구분 사용 중" else "음높이로 구분하기(시험)")
        }
        Note("음높이가 진동이 되풀이되는 간격이 됩니다. 낮은음은 느리고 굵게(50Hz 이하 초당 4번), 높은음은 빠르고 촘촘하게(1200Hz 이상 초당 25번), 한 옥타브마다 간격이 약 2/3로 줄어듭니다. 세기는 소리 크기를 따릅니다. 큰 소리는 펄스가 세고 길게, 작은 소리는 약하고 짧게 납니다(0.4.5). 소리가 멎으면 바로 멈춥니다. 강약은 진단 화면 '음높이로 구분: 강약 비교'에서 진동만으로 확인할 수 있습니다. 음높이가 없는 잡음은 저음 위주일수록 느리게, 고음 위주일수록 빠르게 냅니다.")
        if (pitchOn) {
            KeyValue("지금 음높이", if (st.pitchHz > 0f) "%.0f Hz(뚜렷함 %.0f%%)".format(st.pitchHz, st.tonality * 100) else if (st.pitchPeriodMs > 0f) "잡음(음높이 없음)" else "-")
            KeyValue("펄스 간격", if (st.pitchPeriodMs > 0f) "%.0f ms(초당 %.1f번)".format(st.pitchPeriodMs, 1000f / st.pitchPeriodMs) else "-")
        }
        if (s.mode == ModeChoice.DIRECT || s.mode == ModeChoice.AUTO || s.mode == ModeChoice.PITCH) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("반응 범위 ${s.directRangeDb.roundToInt()} dB", Modifier.width(170.dp))
                Slider(value = s.directRangeDb, onValueChange = { v -> AppSettings.update { it.copy(directRangeDb = v) } }, valueRange = 18f..60f, modifier = Modifier.weight(1f))
            }
            Note("소리가 -6dBFS 이상이면 세기 상한, 그보다 반응 범위만큼 작으면 멈춥니다. 작은 소리까지 느끼려면 넓히고(진동이 잦아짐), 큰 소리만 느끼려면 좁힙니다. 전체를 키우려면 변환 설정의 감도를 올립니다. 효과음 위주는 이 방식(음높이로 구분 포함)에 적용되지 않습니다.")
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { AppSettings.applyGamePreset() }) { Text("게임용(대역 분담)") }
            OutlinedButton(onClick = { AppSettings.applyMusicPreset() }) { Text("음악용(대역 분담)") }
        }
        Note("게임용: 대역 분담 + 효과음 위주(배경음악 거름) + 엔진·배기음 따라가기. 음악용: 대역 분담 + 계속 깔리는 소리에도 반응. 대역 분담은 최근 최대 크기에 맞춰 세기를 정하므로 소리 크기 차이가 덜 납니다.")
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(
                ModeChoice.DIRECT to "소리 크기 그대로",
                ModeChoice.PITCH to "음높이로 구분",
                ModeChoice.BANDS to "대역 분담",
                ModeChoice.DEVICE_ENGINE to "기기 햅틱 엔진",
                ModeChoice.AMPLITUDE to "세기 파형(0.2.0)",
                ModeChoice.AUTO to "자동",
            ).forEach { (m, label) ->
                FilterChip(
                    selected = s.mode == m,
                    enabled = m != ModeChoice.DEVICE_ENGINE || engineOk,
                    onClick = { AppSettings.update { it.copy(mode = m) } },
                    label = { Text(label) },
                )
            }
        }
        Note("지금: ${if (st.engineActive) "기기 햅틱 엔진(HapticGenerator)" else AppSettings.resolveMode(report).name}")
        if (!engineOk) Note("이 기기는 HapticGenerator가 없어 기기 햅틱 엔진을 쓸 수 없습니다.")
        st.engineNote?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        ToggleRow("효과음 위주(배경음악 거르기)", s.effectsOnly) { v -> AppSettings.update { it.copy(effectsOnly = v) } }
        if (s.mode == ModeChoice.DEVICE_ENGINE) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("다시 내보내는 소리 ${(s.engineVolume * 100).roundToInt()}%", Modifier.width(170.dp))
                Slider(value = s.engineVolume, onValueChange = { v -> AppSettings.update { it.copy(engineVolume = v) } }, valueRange = 0f..0.5f, modifier = Modifier.weight(1f))
            }
            Note("기기 햅틱 엔진은 받은 소리를 이 앱이 작게 다시 재생하고, 그 소리에서 기기가 진동을 만듭니다. 게임 소리가 조금 늦게 한 번 더 작게 들립니다. 0%로 하면 진동도 없어질 수 있습니다. 세기 상한과 효과음 위주는 이 방식에 적용되지 않습니다(기기가 정합니다).")
        }
    }
}
