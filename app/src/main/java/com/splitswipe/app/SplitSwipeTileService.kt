package com.splitswipe.app

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService

class SplitSwipeTileService : TileService() {

    private val stateListener: (SplitSwipeState) -> Unit = { state ->
        applyTileState(state)
    }

    override fun onStartListening() {
        super.onStartListening()
        SplitSwipeManager.init(applicationContext)
        SplitSwipeManager.addListener(stateListener)
        SplitSwipeManager.refreshStatus(allowAutoStart = true) { state ->
            applyTileState(state)
        }
    }

    override fun onStopListening() {
        SplitSwipeManager.removeListener(stateListener)
        super.onStopListening()
    }

    override fun onClick() {
        super.onClick()
        SplitSwipeManager.init(applicationContext)
        val current = SplitSwipeManager.getState()
        when (current.status) {
            AppStatus.NO_SHIZUKU, AppStatus.NO_PERMISSION -> {
                openMainActivity()
            }
            AppStatus.RUNNING, AppStatus.STOPPED -> {
                SplitSwipeManager.toggleFromTile { updated ->
                    applyTileState(updated)
                }
            }
            AppStatus.CHECKING, AppStatus.WORKING -> {
                SplitSwipeManager.refreshStatus { refreshed ->
                    if (refreshed.status == AppStatus.RUNNING || refreshed.status == AppStatus.STOPPED) {
                        SplitSwipeManager.toggleFromTile { updated ->
                            applyTileState(updated)
                        }
                    } else {
                        applyTileState(refreshed)
                    }
                }
            }
        }
    }

    private fun applyTileState(state: SplitSwipeState) {
        val tile = qsTile ?: return
        when (state.status) {
            AppStatus.RUNNING -> {
                tile.state = Tile.STATE_ACTIVE
                tile.subtitle = getString(R.string.tile_sub_running)
            }
            AppStatus.STOPPED -> {
                tile.state = Tile.STATE_INACTIVE
                tile.subtitle = getString(R.string.tile_sub_stopped)
            }
            AppStatus.NO_PERMISSION -> {
                tile.state = Tile.STATE_INACTIVE
                tile.subtitle = getString(R.string.tile_sub_no_permission)
            }
            AppStatus.NO_SHIZUKU -> {
                tile.state = Tile.STATE_UNAVAILABLE
                tile.subtitle = getString(R.string.tile_sub_no_shizuku)
            }
            AppStatus.CHECKING, AppStatus.WORKING -> {
                tile.state = Tile.STATE_INACTIVE
                tile.subtitle = getString(R.string.tile_sub_working)
            }
        }
        tile.label = getString(R.string.tile_label)
        tile.updateTile()
    }

    @SuppressLint("StartActivityAndCollapseDeprecated")
    private fun openMainActivity() {
        val intent = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val pendingIntent = PendingIntent.getActivity(
                this,
                0,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            startActivityAndCollapse(pendingIntent)
        } else {
            @Suppress("DEPRECATION")
            startActivityAndCollapse(intent)
        }
    }
}
