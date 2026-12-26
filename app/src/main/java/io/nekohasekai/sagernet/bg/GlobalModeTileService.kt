package io.nekohasekai.sagernet.bg

import android.graphics.drawable.Icon
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.widget.Toast
import androidx.annotation.RequiresApi
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.SagerNet
import io.nekohasekai.sagernet.database.DataStore

/** 独立的全局模式快捷磁贴：点击即可开/关全局模式并重载服务 */
@RequiresApi(24)
class GlobalModeTileService : TileService() {
    private val iconOn by lazy { Icon.createWithResource(this, R.drawable.ic_service_active) }
    private val iconOff by lazy { Icon.createWithResource(this, R.drawable.ic_service_idle) }

    override fun onStartListening() {
        super.onStartListening()
        updateTile()
    }

    override fun onClick() {
        if (isLocked) unlockAndRun(this::toggle) else toggle()
    }

    private fun toggle() {
        DataStore.globalMode = !DataStore.globalMode
        if (DataStore.serviceState.canStop) {
            SagerNet.reloadService()
        }
        Toast.makeText(
            this,
            getString(if (DataStore.globalMode) R.string.global_mode_on else R.string.global_mode_off),
            Toast.LENGTH_SHORT
        ).show()
        updateTile()
    }

    private fun updateTile() {
        qsTile?.apply {
            val isOn = DataStore.globalMode
            label = getString(R.string.global_mode)
            icon = if (isOn) iconOn else iconOff
            state = if (isOn) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
            updateTile()
        }
    }
}
