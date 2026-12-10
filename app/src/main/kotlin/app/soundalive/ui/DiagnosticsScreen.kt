package app.soundalive.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.os.Build
import android.os.VibrationEffect
import android.util.Log
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.soundalive.haptics.HapticOutput
import app.soundalive.haptics.TestVibrations
import app.soundalive.haptics.VibratorReport

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DiagnosticsScreen(report: VibratorReport, wide: Boolean) {
    val context = LocalContext.current
    val output = remember(report) { HapticOutput(context, report) }
    TestVibrations.minControlPointMs = report.envelopeMinControlPointMs ?: 1
    var lastError by remember { mutableStateOf<String?>(null) }
    val play: (() -> android.os.VibrationEffect) -> Unit = { build -> lastError = output.tryPlay(build) }
    val conf = LocalConfiguration.current
    val screen = "${conf.screenWidthDp}×${conf.screenHeightDp}dp (${if (wide) "넓은 화면: 두 단" else "좁은 화면: 한 단"})"
    val appVersion = remember { runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull() ?: "?" }
    val text = "앱 버전: $appVersion\n" + report.toText(screen)

    AdaptiveColumns(
        wide,
        left = {
            Section("기기") {
                KeyValue("앱 버전", appVersion)
                KeyValue("기종", "${report.manufacturer} ${report.model}")
                KeyValue("기기 코드", report.device)
                KeyValue("Android", "${report.androidRelease} (API ${report.sdkInt})")
                KeyValue("화면", screen)
                Note("폴더블은 접고 펼칠 때 화면 폭이 바뀌어 이 값과 화면 배치가 달라집니다. 진동 값은 같아야 합니다.")
                var displays by remember { mutableStateOf(app.soundalive.haptics.DisplayInfo.describe(context)) }
                displays.forEach { Note(it) }
                OutlinedButton(onClick = { displays = app.soundalive.haptics.DisplayInfo.describe(context) }) { Text("화면 상태 다시 읽기") }
                Note("이 앱은 화면을 켜 두는 설정(화면 켜짐 유지, wake lock)을 쓰지 않습니다. 캡처 중에는 10초마다 화면 상태를 logcat(SoundAliveCapture)에 남깁니다.")
            }
            Section("진동 모터가 알려 주는 값") {
                KeyValue("진동 모터", if (report.hasVibrator) "있음" else "없음")
                KeyValue("세기 제어", if (report.hasAmplitudeControl) "됨" else "안 됨(켜기/끄기만)")
                KeyValue("모터 수", report.vibratorIds?.let { "${it.size}개 (ID ${it.joinToString()})" } ?: "API 31 미만이라 확인 불가")
                report.motorDetails.forEach { Note("  $it") }
                KeyValue("공진 주파수", report.resonantFrequencyHz?.let { if (it.isNaN()) "알 수 없음" else "%.1f Hz".format(it) } ?: "API 34 미만")
                KeyValue("Q 값", report.qFactor?.let { if (it.isNaN()) "알 수 없음" else "%.2f".format(it) } ?: "API 34 미만")
                KeyValue("엔벨로프", when {
                    report.sdkInt < 36 -> "API 36 미만이라 없음"
                    report.envelopeSupported -> "됨 (제어점 ${report.envelopeMaxSize}개, 간격 ${report.envelopeMinControlPointMs}~${report.envelopeMaxControlPointMs}ms)"
                    else -> "안 됨"
                })
                val f = report.frequency
                KeyValue("주파수 제어", when {
                    f != null -> "%.0f~%.0f Hz, 최대 %.2f G".format(f.minHz, f.maxHz, f.maxAccelerationGs)
                    report.sdkInt < 36 -> "API 36 미만이라 확인 불가"
                    else -> "없음"
                })
                f?.samples?.forEach { (hz, g) -> Note("  %.0f Hz → %.2f G".format(hz, g)) }
                KeyValue("기본 효과", report.primitives?.entries?.joinToString { "${it.key} ${if (it.value) "O" else "X"}" } ?: "API 30 미만")
                KeyValue("미리 정의된 효과", report.effects?.entries?.joinToString { "${it.key} ${it.value}" } ?: "-")
                KeyValue("HapticGenerator", report.hapticGeneratorAvailable?.let { if (it) "됨" else "안 됨" } ?: "API 31 미만")
                app.soundalive.haptics.VibratorReport.systemIntensities(context).forEach { (k, v) -> KeyValue(k, v) }
                KeyValue("터치 진동 설정", report.touchFeedbackEnabled?.let { if (it) "켜짐" else "꺼짐" } ?: "알 수 없음")
                report.probeErrors.forEach { Text("읽기 오류: $it", color = MaterialTheme.colorScheme.error) }
            }
            Section("기록") {
                Note("이 값을 복사하거나 공유해서 기기별 표에 남깁니다. 같은 내용이 logcat(태그 SoundAliveDiag)에도 찍힙니다.")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = {
                        context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("sound-alive", text))
                        Log.i("SoundAliveDiag", text)
                    }) { Text("복사") }
                    OutlinedButton(onClick = {
                        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
                        context.startActivity(Intent.createChooser(send, "진단 값 공유"))
                    }) { Text("공유") }
                }
            }
        },
        right = {
            lastError?.let {
                Section("시험 진동 오류") {
                    Text(it, color = MaterialTheme.colorScheme.error)
                    Note("이 기기에서 이 진동을 만들 수 없었습니다. 이 문장을 기록에 남겨 주세요.")
                }
            }
            Section("체감 시험 패턴") {
                Note("변환을 거치지 않고 모터에 바로 넣는 패턴입니다(세기 상한은 곱합니다). 패턴은 두 번 반복합니다.")
                Note("여기서도 약·중·강이 구분되지 않으면 기기 쪽 한계입니다(모터, 또는 설정 > 소리 및 진동 > 진동 세기의 '미디어' 값). 여기서는 구분되는데 게임·음악에서 일률적이면 변환 쪽 문제입니다.")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { play { TestVibrations.steps(listOf(0.3f, 0.6f, 1f)) } }) { Text("약·중·강(세기 파형)") }
                    OutlinedButton(onClick = { play { TestVibrations.steps(listOf(0.1f, 0.2f, 0.3f)) } }) { Text("아주 약하게 10·20·30%") }
                    OutlinedButton(onClick = { play { TestVibrations.ramp() } }) { Text("0→100% 천천히(4초)") }
                }
                if (Build.VERSION.SDK_INT >= 31 && report.primitives != null) {
                    val ok = report.primitives.filterValues { it }.keys
                    val thud = VibrationEffect.Composition.PRIMITIVE_THUD
                    val click = VibrationEffect.Composition.PRIMITIVE_CLICK
                    val tick = VibrationEffect.Composition.PRIMITIVE_TICK
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if ("THUD" in ok) Button(onClick = { play { TestVibrations.primitiveSteps(thud, listOf(0.3f, 0.6f, 1f)) } }) { Text("THUD 약·중·강") }
                        if ("CLICK" in ok) OutlinedButton(onClick = { play { TestVibrations.primitiveSteps(click, listOf(0.3f, 0.6f, 1f)) } }) { Text("CLICK 약·중·강") }
                        val alt = listOf("THUD" to thud, "CLICK" to click, "TICK" to tick).filter { it.first in ok }.map { it.second }
                        if (alt.size >= 2) Button(onClick = { play { TestVibrations.alternate(alt) } }) { Text("THUD·CLICK·TICK 번갈아") }
                        if ("CLICK" in ok) OutlinedButton(onClick = { play { TestVibrations.spacing(click) } }) { Text("간격 줄이기 300→20ms") }
                    }
                    Note("간격 줄이기: CLICK을 300·150·80·40·20ms 간격으로 세 번씩. 따로 느껴지는 가장 짧은 간격을 알려 주세요. 그보다 촘촘한 타격은 이어진 진동처럼 뭉칩니다.")
                }
                val settings = app.soundalive.AppSettings.current.hapticSettings().curve
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { play { TestVibrations.curveSteps(app.soundalive.core.IntensityCurve(app.soundalive.core.IntensityCurve.Kind.LINEAR_DB)) } }) { Text("-20·-10·0dB: 0.3.0 곡선") }
                    Button(onClick = { play { TestVibrations.curveSteps(settings) } }) { Text("-20·-10·0dB: 지금 곡선") }
                }
                Note("같은 세 소리 크기(-20, -10, 0dB)를 0.3.0의 dB 1:1 곡선과 지금 설정한 곡선으로 낸 것입니다. 지금 곡선: " +
                    listOf(-20f, -10f, 0f).joinToString(" · ") { "${(settings.map(it) * 100).toInt()}%" } + ", 0.3.0: 10% · 32% · 100%")
            }
            Section("세기별 시험 진동") {
                Note("모든 시험 진동은 위의 세기 상한을 곱해서 냅니다. 100%가 모터의 정상 최대입니다.")
                if (!report.hasAmplitudeControl) Note("이 기기는 세기 제어가 없어 0이 아닌 세기는 모두 같은 세기로 납니다.")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(0.1f, 0.25f, 0.5f, 0.75f, 1f).forEach { lv ->
                        Button(onClick = { play { TestVibrations.amplitude(lv) } }) { Text("${(lv * 100).toInt()}%") }
                    }
                }
                Note("길이 시험(세기 제어 없는 기기용)")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(10L, 20L, 40L, 80L).forEach { ms ->
                        OutlinedButton(onClick = { play { TestVibrations.onOff(ms, report.hasAmplitudeControl) } }) { Text("${ms}ms") }
                    }
                }
            }
            Section("주파수별 시험 진동") {
                val f = report.frequency
                if (Build.VERSION.SDK_INT >= 36 && TestVibrations.supportsFrequencyTests(report) && f != null) {
                    val res = report.resonantFrequencyHz?.takeIf { !it.isNaN() && it in f.minHz..f.maxHz }
                    val freqs = (0..4).map { f.minHz + (f.maxHz - f.minHz) * it / 4 }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        freqs.forEach { hz ->
                            Button(onClick = { play { TestVibrations.frequency(hz) } }) { Text("%.0f Hz".format(hz)) }
                        }
                        if (res != null) {
                            Button(onClick = { play { TestVibrations.frequency(res) } }) { Text("공진 %.0f Hz".format(res)) }
                        }
                    }
                    OutlinedButton(onClick = {
                        play { TestVibrations.sweep(f.minHz, f.maxHz, report.envelopeMaxControlPointMs ?: 1000) }
                    }) { Text("최저→최고 훑기(2초)") }
                    Note("주파수마다 같은 진폭을 넣어도 손에 느껴지는 세기는 다릅니다. 공진 주파수 근처가 가장 셉니다.")
                } else {
                    Note(
                        when {
                            Build.VERSION.SDK_INT < 36 -> "주파수 제어 API는 Android 16(API 36)부터라 이 기기에서는 시험할 수 없습니다."
                            !report.envelopeSupported -> "이 기기는 엔벨로프 효과를 지원하지 않아 주파수를 직접 정할 수 없습니다."
                            else -> "이 기기는 주파수 프로필을 알려 주지 않습니다(getFrequencyProfile()이 null)."
                        }
                    )
                }
                if (Build.VERSION.SDK_INT >= 36 && report.envelopeSupported) {
                    Note("날카로움 시험(BasicEnvelopeBuilder)")
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(0f, 0.5f, 1f).forEach { s ->
                            OutlinedButton(onClick = { play { TestVibrations.sharpness(s) } }) { Text("날카로움 $s") }
                        }
                    }
                }
            }
            Section("기본 효과(primitive) 시험") {
                val prims = report.primitives
                if (Build.VERSION.SDK_INT >= 30 && prims != null) {
                    val ids = buildMap {
                        put("CLICK", VibrationEffect.Composition.PRIMITIVE_CLICK)
                        put("TICK", VibrationEffect.Composition.PRIMITIVE_TICK)
                        put("QUICK_RISE", VibrationEffect.Composition.PRIMITIVE_QUICK_RISE)
                        put("SLOW_RISE", VibrationEffect.Composition.PRIMITIVE_SLOW_RISE)
                        put("QUICK_FALL", VibrationEffect.Composition.PRIMITIVE_QUICK_FALL)
                        if (Build.VERSION.SDK_INT >= 31) {
                            put("THUD", VibrationEffect.Composition.PRIMITIVE_THUD)
                            put("SPIN", VibrationEffect.Composition.PRIMITIVE_SPIN)
                            put("LOW_TICK", VibrationEffect.Composition.PRIMITIVE_LOW_TICK)
                        }
                    }
                    val supported = prims.filterValues { it }.keys
                    if (supported.isEmpty()) Note("지원하는 기본 효과가 없습니다.")
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        supported.forEach { name ->
                            ids[name]?.let { id -> OutlinedButton(onClick = { play { TestVibrations.primitive(id) } }) { Text(name) } }
                        }
                    }
                } else Note("API 30 미만")
            }
            val ids = report.vibratorIds
            if (Build.VERSION.SDK_INT >= 33 && ids != null && ids.size >= 2) {
                Section("모터별 시험") {
                    Note("모터가 ${ids.size}개입니다. 하나씩 울려서 어느 쪽 모터인지 확인하고, 반대면 변환 설정의 '모터 좌우 바꾸기'를 켭니다.")
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ids.forEach { id ->
                            OutlinedButton(onClick = { lastError = output.playOn(id, TestVibrations.amplitude(0.8f)) }) { Text("모터 $id") }
                        }
                    }
                }
            }
            Section("멈춤") {
                Button(onClick = { output.stop() }) { Text("지금 진동 멈춤") }
            }
        },
    )
}
