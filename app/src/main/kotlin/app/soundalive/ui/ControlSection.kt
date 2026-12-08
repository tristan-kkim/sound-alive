package app.soundalive.ui

import android.app.StatusBarManager
import android.content.ComponentName
import android.content.Intent
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import app.soundalive.AppSettings
import app.soundalive.R
import app.soundalive.control.OverlayService
import app.soundalive.control.ToggleTileService

/** 게임 중에 진동을 켜고 끄는 방법: 떠 있는 버튼, 빠른 설정 타일. */
@Composable
fun ControlSection() {
    val context = LocalContext.current
    val s by AppSettings.state.collectAsStateWithLifecycle()
    var canOverlay by remember { mutableStateOf(Settings.canDrawOverlays(context)) }
    var tileMsg by remember { mutableStateOf<String?>(null) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    // 권한 화면에서 돌아오면 다시 확인하고, 켜 둔 설정이면 버튼을 띄운다.
    LaunchedEffect(lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            canOverlay = Settings.canDrawOverlays(context)
            OverlayService.sync(context)
        }
    }

    Section("게임 중 켜기/끄기") {
        Note("떠 있는 버튼과 빠른 설정 타일은 진동만 켜고 끕니다. 캡처는 계속 유지되므로 다시 켤 때 화면 공유 동의를 또 받지 않습니다.")
        ToggleRow("떠 있는 버튼 표시", s.overlay && canOverlay) { want ->
            if (want && !Settings.canDrawOverlays(context)) {
                AppSettings.update { it.copy(overlay = true) }
                context.startActivity(
                    Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}"))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            } else {
                AppSettings.update { it.copy(overlay = want) }
                OverlayService.sync(context)
            }
        }
        if (s.overlay && !canOverlay) Note("'다른 앱 위에 표시' 권한을 허용하면 버튼이 뜹니다.")
        Note("버튼: 누르면 켬/끔, 끌어서 옮기기, 길게 누르면 앱 열기. 캡처 중이 아닐 때는 시스템이 잠시 뒤 버튼을 거둘 수 있습니다.")
        if (Build.VERSION.SDK_INT >= 33) {
            OutlinedButton(onClick = {
                val sbm = context.getSystemService(StatusBarManager::class.java)
                sbm.requestAddTileService(
                    ComponentName(context, ToggleTileService::class.java),
                    "sound-alive 진동",
                    Icon.createWithResource(context, R.drawable.ic_notification),
                    context.mainExecutor,
                ) { code -> tileMsg = if (code == StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ADDED || code == StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED) "빠른 설정에 있습니다" else "추가하지 않았습니다($code)" }
            }) { Text("빠른 설정에 타일 추가") }
        } else {
            Note("빠른 설정 편집에서 'sound-alive 진동' 타일을 끌어다 놓으면 됩니다.")
        }
        tileMsg?.let { Note(it) }
    }
}
