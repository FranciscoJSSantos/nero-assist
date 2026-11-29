package com.nero.assist.service

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.service.quicksettings.TileService
import com.nero.assist.NeroApp

/**
 * "Acordado" = escutando a palavra de ativação em segundo plano. "Dormindo" = microfone liberado;
 * o Nero só responde pelo botão do app, pelo bloco de Configurações rápidas ou pelo botão power.
 */
object NeroPower {

    val isAwake get() = WakeWordService.running.value

    /** Liga/desliga. Devolve null se deu certo, ou o motivo de não conseguir acordar. */
    fun setAwake(ctx: Context, on: Boolean): String? {
        val app = ctx.applicationContext
        if (on) {
            if (app.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED)
                return "Falta a permissão de microfone."
            if (!NeroApp.vosk.isModelReady()) return "Falta baixar a voz offline no app."
            NeroApp.settings.wakeWordEnabled = true
            runCatching { WakeWordService.start(app) }.onFailure { return "O Android não deixou ligar agora: abra o app." }
        } else {
            NeroApp.settings.wakeWordEnabled = false
            WakeWordService.stop(app)
        }
        refreshTile(app)
        return null
    }

    fun refreshTile(ctx: Context) = runCatching {
        TileService.requestListeningState(ctx, ComponentName(ctx, NeroTileService::class.java))
    }
}
