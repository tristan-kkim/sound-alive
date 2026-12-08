package app.soundalive.control

import android.graphics.drawable.Icon
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import app.soundalive.AppSettings
import app.soundalive.R

/** 빠른 설정 타일: 진동만 켜고 끈다(캡처는 유지). */
class ToggleTileService : TileService() {
    override fun onStartListening() {
        super.onStartListening()
        AppSettings.init(this)
        update()
    }

    override fun onClick() {
        super.onClick()
        OverlayService.toggle(this)
        update()
    }

    private fun update() {
        val tile = qsTile ?: return
        val on = AppSettings.current.enabled
        tile.state = if (on) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.label = "sound-alive 진동"
        if (Build.VERSION.SDK_INT >= 29) tile.subtitle = if (on) "켬" else "끔"
        tile.icon = Icon.createWithResource(this, R.drawable.ic_notification)
        tile.updateTile()
    }
}
