package app.soundalive.ui

import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.soundalive.capture.CaptureService
import app.soundalive.capture.CaptureState
import app.soundalive.core.CaptureStatus
import app.soundalive.haptics.VibratorReport
import androidx.compose.runtime.remember

@Composable
fun CaptureScreen(wide: Boolean, onStart: () -> Unit, onStop: () -> Unit) {
    val st by CaptureState.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val report = remember { VibratorReport.read(context) }

    AdaptiveColumns(
        wide,
        left = {
            Section("다른 앱 소리를 진동으로") {
                Note("시작하면 Android가 화면 공유(녹화) 동의를 묻습니다. 이 앱은 화면은 받지 않고 소리만 받습니다.")
                Note("동의 후 게임으로 넘어가면 됩니다. 알림의 '멈춤'이나 상태 표시줄의 공유 중지로도 끌 수 있습니다.")
                Note("이 앱은 화면을 켜 두지 않습니다. 화면이 꺼져도 캡처와 진동은 포그라운드 서비스로 이어집니다. 다만 Android는 화면이 '잠기면' 캡처를 끝냅니다(앱이 막을 수 없음). 화면을 끄고 쓰려면 기기 설정의 '화면 꺼진 뒤 자동 잠금' 시간을 늘려 두세요.")
                if (st.running) {
                    Button(onClick = onStop, colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)) { Text("캡처 멈춤") }
                } else {
                    Button(onClick = onStart) { Text("캡처 시작") }
                }
                st.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                if (!st.running) st.stoppedReason?.let { Note("멈춘 이유: $it") }
            }
            if (st.screenLog.isNotEmpty()) {
                Section("화면 꺼짐 기록") {
                    st.screenLog.forEach { Note(it) }
                    Note("화면을 껐다 켜면 '꺼진 동안 소리 구간 N개, 진동 명령 N개'가 남습니다. 0이 아니면 꺼진 동안에도 동작한 것입니다.")
                }
            }
            QuickModeSection(report, st)
            EqSection(st)
            Section("상태") {
                val (label, detail) = statusText(st.running, st.status, st.activeUsages)
                Text(label, style = MaterialTheme.typography.titleMedium,
                    color = if (st.status == CaptureStatus.LIKELY_BLOCKED) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
                Note(detail)
                Meter("소리 크기", st.level)
                Meter("저음", st.bass)
                Meter("효과음", st.foreground)
                Meter("음높이", st.pitch)
                Meter("진동 세기", st.amplitude)
                KeyValue("좌우", if (st.channels >= 2) "%s %.0f%%".format(if (st.pan < -0.05f) "왼쪽" else if (st.pan > 0.05f) "오른쪽" else "가운데", kotlin.math.abs(st.pan) * 100) else "-")
                KeyValue("퍼짐", "%.0f%%".format(st.width * 100))
            }
        },
        right = {
            Section("측정값") {
                KeyValue("지금 재생 중인 소리", if (st.activeUsages.isEmpty()) "없음" else st.activeUsages.joinToString())
                KeyValue("진동 방식", st.mode.ifEmpty { "-" })
                KeyValue("표본율", if (st.sampleRate > 0) "${st.sampleRate} Hz" else "-")
                KeyValue("받는 채널", if (st.channels > 0) "${st.channels}채널(좌우 분석)" else "-")
                if (st.channelProbe.isNotEmpty()) KeyValue("다채널 시험", st.channelProbe)
                KeyValue("캡처 버퍼", if (st.bufferMs > 0) "%.0f ms".format(st.bufferMs) else "-")
                KeyValue("처리 시간(10ms당)", "%.2f ms".format(st.processMs))
                KeyValue("진동 명령", "%.0f 회/초".format(st.commandsPerSec))
                Note("캡처 버퍼와 갱신 간격이 지연의 대부분입니다. 실제 체감 지연은 기기에서 확인해야 합니다.")
            }
            Section("캡처가 안 되는 경우") {
                Note("Android는 다음 조건을 모두 갖춘 소리만 다른 앱이 캡처하게 합니다.")
                Note("1. 소리의 용도가 GAME, MEDIA, UNKNOWN 중 하나")
                Note("2. 그 앱이 캡처를 허용(매니페스트 allowAudioPlaybackCapture, 캡처 정책 ALLOW_CAPTURE_BY_ALL). Android 10 이상을 대상으로 만든 앱은 따로 막지 않으면 허용")
                Note("3. 같은 사용자 프로필(업무 프로필과 개인 프로필 사이는 안 됨)")
                Note("막힌 앱의 소리는 오류 없이 무음으로 들어옵니다. 그래서 '재생 중인 소리가 있는데 신호가 계속 0'이면 막혔다고 추정합니다. 앱이 재생을 열어 둔 채 조용할 때도 같은 표시가 나올 수 있습니다.")
            }
            ControlSection()
            ConversionSettings(report)
        },
    )
}

private fun statusText(running: Boolean, s: CaptureStatus, usages: List<String>): Pair<String, String> {
    if (!running) return "꺼짐" to "캡처를 시작하면 여기에 상태가 나옵니다."
    return when (s) {
        CaptureStatus.STARTING -> "시작하는 중" to "신호를 기다리고 있습니다."
        CaptureStatus.RECEIVING -> "소리를 받고 있음" to "받은 소리를 진동으로 바꾸고 있습니다."
        CaptureStatus.QUIET -> "조용함" to "지금 소리를 내는 앱이 없습니다. 게임을 켜고 소리가 나게 해 보세요."
        CaptureStatus.LIKELY_BLOCKED -> {
            val capturable = usages.any { it in CaptureService.CAPTURABLE_USAGES }
            "캡처가 막힌 것 같음" to if (capturable) {
                "재생 중인 소리(${usages.joinToString()})가 있는데 받은 신호가 계속 0입니다. 그 앱이 다른 앱의 캡처를 막아 두었거나, 재생은 열어 둔 채 지금 조용한 것(일시정지·로딩 등)입니다. 소리가 나는데도 계속 이 표시면 막힌 것이고, 이 앱에서는 우회할 수 없습니다."
            } else {
                "지금 나는 소리(${usages.joinToString()})는 Android가 캡처를 허락하지 않는 용도입니다(GAME, MEDIA, UNKNOWN만 가능)."
            }
        }
    }
}
