package app.soundalive

import android.Manifest
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.soundalive.capture.CaptureService
import app.soundalive.haptics.VibratorReport
import app.soundalive.playback.TestSoundPlayer
import app.soundalive.ui.CaptureScreen
import app.soundalive.ui.DiagnosticsScreen
import app.soundalive.ui.TestSoundScreen
import kotlin.math.roundToInt

class MainActivity : ComponentActivity() {
    private val player by lazy { (application as SoundAliveApp).player }

    private val projectionLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val data = r.data
        if (r.resultCode == RESULT_OK && data != null) {
            player.stop()
            CaptureService.start(this, r.resultCode, data)
        } else {
            app.soundalive.capture.CaptureState.mutable.value =
                app.soundalive.capture.CaptureUiState(error = "화면 공유(소리 캡처)를 허용하지 않았습니다")
        }
    }

    private val permissionLauncher = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { granted ->
        if (granted[Manifest.permission.RECORD_AUDIO] == true) launchProjection()
        else app.soundalive.capture.CaptureState.mutable.value =
            app.soundalive.capture.CaptureUiState(error = "녹음 권한이 없으면 다른 앱 소리를 받을 수 없습니다")
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AppSettings.init(this)
        enableEdgeToEdge()
        val report = VibratorReport.read(this)
        Log.i("SoundAliveDiag", report.toText())
        app.soundalive.control.OverlayService.sync(this)
        setContent {
            val dark = isSystemInDarkTheme()
            MaterialTheme(colorScheme = if (dark) darkColorScheme() else lightColorScheme()) {
                Surface(Modifier.fillMaxSize()) {
                    App(report, player, onStartCapture = ::requestCapture, onStopCapture = { CaptureService.stop(this) })
                }
            }
        }
    }

    private fun requestCapture() {
        val needed = buildList {
            add(Manifest.permission.RECORD_AUDIO)
            if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
        }.filter { ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED }
        if (needed.isEmpty()) launchProjection() else permissionLauncher.launch(needed.toTypedArray())
    }

    private fun launchProjection() {
        val mpm = getSystemService(MediaProjectionManager::class.java)
        // 소리만 받으므로 앱 창 하나가 아니라 기본 화면 전체를 고르게 한다(Android 14+에서 고르는 단계를 없앤다).
        val intent = if (Build.VERSION.SDK_INT >= 34) {
            mpm.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())
        } else {
            mpm.createScreenCaptureIntent()
        }
        projectionLauncher.launch(intent)
    }
}

/** 모든 화면에서 같은 플레이어를 쓰려고 Application에 둔다(접기/펼치기로 Activity가 다시 만들어져도 유지). */
class SoundAliveApp : android.app.Application() {
    val player by lazy { TestSoundPlayer(this) }

    override fun onCreate() {
        super.onCreate()
        AppSettings.init(this)
    }
}

@Composable
private fun App(report: VibratorReport, player: TestSoundPlayer, onStartCapture: () -> Unit, onStopCapture: () -> Unit) {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    val settings by AppSettings.state.collectAsStateWithLifecycle()
    // 펼친 폴더블·태블릿처럼 폭이 600dp 이상이면 두 단으로 보여 준다.
    val wide = LocalConfiguration.current.screenWidthDp >= 600

    Column(Modifier.fillMaxSize().safeDrawingPadding()) {
        val context = androidx.compose.ui.platform.LocalContext.current
        MasterBar(settings, onOff = {
            // 지금 울리고 있는 시험 진동(최대 2초)까지 바로 멈춘다.
            VibratorReport.vibrator(context).cancel()
            player.stop()
            onStopCapture()
            AppSettings.update { it.copy(enabled = false) }
        })
        PrimaryTabRow(selectedTabIndex = tab) {
            listOf("기기 진단", "시험 소리", "실시간 캡처").forEachIndexed { i, t ->
                Tab(selected = tab == i, onClick = { tab = i }, text = { Text(t) })
            }
        }
        when (tab) {
            0 -> DiagnosticsScreen(report, wide)
            1 -> TestSoundScreen(report, player, wide)
            else -> CaptureScreen(wide, onStartCapture, onStopCapture)
        }
    }
}

@Composable
private fun MasterBar(settings: UserSettings, onOff: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("sound-alive", style = MaterialTheme.typography.titleLarge)
            Spacer(Modifier.weight(1f))
            if (settings.enabled) {
                Button(onClick = onOff, colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)) {
                    Text("진동 끄기")
                }
            } else {
                Button(onClick = { AppSettings.update { it.copy(enabled = true) } }) { Text("진동 켜기") }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("세기 상한 ${(settings.intensity * 100).roundToInt()}%", Modifier.width(120.dp))
            Slider(
                value = settings.intensity,
                onValueChange = { v -> AppSettings.update { it.copy(intensity = v) } },
                valueRange = 0f..1f,
                modifier = Modifier.weight(1f),
            )
        }
        if (!settings.enabled) {
            Text("진동이 꺼져 있습니다. 어떤 진동도 나지 않습니다.", color = MaterialTheme.colorScheme.error)
        }
    }
}
