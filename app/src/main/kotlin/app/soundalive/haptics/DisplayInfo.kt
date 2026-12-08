package app.soundalive.haptics

import android.content.Context
import android.hardware.display.DisplayManager
import android.view.Display

/**
 * 지금 켜져 있는 화면 목록. 폴더블은 안쪽 화면과 커버 화면이 따로 잡힌다.
 * "화면이 계속 켜져 있다"는 증상을 확인할 때 캡처 중 이 값을 logcat(SoundAliveCapture)에 남긴다.
 */
object DisplayInfo {
    fun describe(context: Context): List<String> = runCatching {
        val dm = context.getSystemService(DisplayManager::class.java)
        dm.displays.map { d -> "화면 ${d.displayId} \"${d.name}\": ${stateName(d.state)}" }
    }.getOrDefault(emptyList())

    fun stateName(state: Int) = when (state) {
        Display.STATE_ON -> "켜짐"
        Display.STATE_OFF -> "꺼짐"
        Display.STATE_DOZE, Display.STATE_DOZE_SUSPEND -> "대기(AOD)"
        Display.STATE_ON_SUSPEND -> "켜짐(절전)"
        Display.STATE_VR -> "VR"
        else -> "알 수 없음($state)"
    }
}
