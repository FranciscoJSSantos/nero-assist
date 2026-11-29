package com.nero.assist.service

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Intent
import android.graphics.drawable.Icon
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.nero.assist.R
import com.nero.assist.ui.MainActivity

/** Bloco nas Configurações rápidas: um toque acorda ou põe o Nero para dormir. */
class NeroTileService : TileService() {

    override fun onStartListening() = render()

    override fun onClick() {
        val target = !NeroPower.isAwake
        val error = NeroPower.setAwake(this, target)
        if (error != null) openApp() else render(expectAwake = target)
    }

    private fun render(expectAwake: Boolean? = null) {
        val tile = qsTile ?: return
        // O serviço sobe de forma assíncrona: logo após o clique usamos o estado pedido.
        val awake = expectAwake ?: NeroPower.isAwake
        tile.state = if (awake) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.label = "Nero"
        if (Build.VERSION.SDK_INT >= 29) tile.subtitle = if (awake) "Acordado" else "Dormindo"
        tile.icon = Icon.createWithResource(this, R.drawable.ic_nero)
        tile.updateTile()
    }

    @SuppressLint("StartActivityAndCollapseDeprecated")
    private fun openApp() {
        val intent = Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (Build.VERSION.SDK_INT >= 34) {
            startActivityAndCollapse(PendingIntent.getActivity(this, 0, intent, PendingIntent.FLAG_IMMUTABLE))
        } else {
            @Suppress("DEPRECATION") startActivityAndCollapse(intent)
        }
    }
}
