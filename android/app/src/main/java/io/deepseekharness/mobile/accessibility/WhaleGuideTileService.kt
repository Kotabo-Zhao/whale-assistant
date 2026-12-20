package io.deepseekharness.mobile.accessibility

import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.widget.Toast
import io.deepseekharness.mobile.AppLanguage

/** User-added Android shortcut. Never starts in tap, scroll or microphone mode. */
class WhaleGuideTileService : TileService() {
    override fun onStartListening() {
        super.onStartListening()
        refresh()
    }

    override fun onClick() {
        super.onClick()
        val english = AppLanguage.current(this) == "en"
        if (isLocked || !GuideBridge.toggleGuideOnly(this)) {
            Toast.makeText(this, if (english) "Open Whale → + → Screen guide to set up access."
                else "请在小鲸的「＋」里设置随行助手。", Toast.LENGTH_SHORT).show()
        }
        refresh()
    }

    private fun refresh() {
        qsTile?.apply {
            label = if (AppLanguage.current(this@WhaleGuideTileService) == "en") "Screen guide" else "随行助手"
            state = if (DeepSeekAccessibilityService.current()?.guide != null) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
            updateTile()
        }
    }
}
