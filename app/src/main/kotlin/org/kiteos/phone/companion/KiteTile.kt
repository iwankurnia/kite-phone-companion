package org.kiteos.phone.companion

import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService

/**
 * The "KiteOS" Quick Settings tile: auto-connect on or off (AutoConnect).
 * A plain on/off switch (owner, 2026-12-08; AutoConnect.set): on, the
 * companion manages USB and Wireless debugging; off, both are off and left
 * to the owner. Its line says whether debugging is open now.
 * Before a KiteOS computer has paired and granted the permission, the tile
 * says so and opens the setup guide instead.
 */
class KiteTile : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        show()
    }

    override fun onClick() {
        super.onClick()
        if (!AutoConnect.allowed(this)) {
            openGuide()
            return
        }
        AutoConnect.set(this, !AutoConnect.isOn(this))
        show()
    }

    private fun show() {
        val tile = qsTile ?: return
        val allowed = AutoConnect.allowed(this)
        val on = AutoConnect.isOn(this)
        tile.state = if (on) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.label = getString(R.string.tile_label)
        tile.subtitle = getString(
            when {
                !allowed -> R.string.tile_pair_first
                on && AutoConnect.wanted(this) -> R.string.tile_on
                on -> R.string.tile_resting
                else -> R.string.tile_off
            }
        )
        tile.updateTile()
    }

    private fun openGuide() {
        val intent = Intent(this, SetupActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (Build.VERSION.SDK_INT >= 34) {
            startActivityAndCollapse(
                PendingIntent.getActivity(this, 0, intent, PendingIntent.FLAG_IMMUTABLE)
            )
        } else {
            @Suppress("DEPRECATION")
            startActivityAndCollapse(intent)
        }
    }
}
