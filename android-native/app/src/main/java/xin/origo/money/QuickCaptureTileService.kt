package xin.origo.money

import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService

/** 系统下拉控制中心「记元识图」快捷磁贴：点一下自动收起控制中心，无障碍零弹窗截屏交视觉 AI 识图。 */
class QuickCaptureTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        refreshTile()
    }

    private fun refreshTile() {
        val tile = qsTile ?: return
        val ready = AutoBookkeeping.activeService != null && AutoBookkeeping.hasSessionHint(this)
        tile.state = if (ready) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.label = "记元识图"
        if (Build.VERSION.SDK_INT >= 29) {
            tile.subtitle = if (ready) "AI 截屏记账" else "去开启无障碍"
        }
        tile.updateTile()
    }

    override fun onClick() {
        super.onClick()
        unlockAndRun {
            if (Build.VERSION.SDK_INT >= 30 && AutoBookkeeping.requestManualVisionCapture(this)) {
                return@unlockAndRun
            }
            val intent = Intent(this, RootActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra(AutoBookkeeping.EXTRA_OPEN_AUTO_SETTINGS, true)
            if (Build.VERSION.SDK_INT >= 34) {
                val pi = PendingIntent.getActivity(
                    this,
                    4209,
                    intent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
                startActivityAndCollapse(pi)
            } else {
                @Suppress("DEPRECATION")
                startActivityAndCollapse(intent)
            }
        }
    }
}
