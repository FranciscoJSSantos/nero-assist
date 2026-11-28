package com.nero.assist.ui

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import com.nero.assist.NeroApp

/**
 * Ponto de entrada do gesto de assistente (ACTION_ASSIST), do atalho da notificação e de atalhos externos.
 * Só dispara a sessão e fecha; a interface é o overlay.
 */
class AssistantActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Settings.canDrawOverlays(this)) {
            NeroApp.controller.startVoiceSession()
        } else {
            // Sem overlay, mostra a conversa na tela principal.
            startActivity(Intent(this, MainActivity::class.java).putExtra(MainActivity.EXTRA_LISTEN, true))
        }
        finish()
        overridePendingTransition(0, 0)
    }
}
