package dev.aether.control

import android.graphics.drawable.Icon
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import dev.aether.control.net.RemoteCommand

/**
 * Play/pause from the notification shade.
 *
 * Music transport is the one action people want without opening an app, so it
 * gets the single tile. The tile is unavailable, not silently broken, until a
 * machine is paired.
 */
class MediaTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        render()
    }

    override fun onClick() {
        if (!RemoteCommand.configured(this)) {
            render()
            return
        }
        // No optimistic state: the tile reflects pairing, not the media
        // session, and a failed dispatch must not leave it claiming success.
        RemoteCommand.dispatch(this, "media.playpause") { _, _ -> render() }
    }

    private fun render() {
        val tile = qsTile ?: return
        val paired = RemoteCommand.configured(this)
        tile.label = "Aether"
        tile.state = if (paired) Tile.STATE_ACTIVE else Tile.STATE_UNAVAILABLE
        tile.icon = Icon.createWithResource(this, R.drawable.ic_widget_play)
        tile.updateTile()
    }
}
