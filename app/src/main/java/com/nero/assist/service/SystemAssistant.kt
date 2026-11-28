package com.nero.assist.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.service.voice.VoiceInteractionService
import android.service.voice.VoiceInteractionSession
import android.service.voice.VoiceInteractionSessionService
import android.speech.RecognitionService
import android.speech.SpeechRecognizer
import android.util.Log
import com.nero.assist.NeroApp

/**
 * Permite escolher o Nero em Configurações > Apps padrão > App assistente digital.
 * Assim, segurar o botão power/home (ou deslizar do canto) chama o Nero em vez do Gemini.
 */
class NeroVoiceInteractionService : VoiceInteractionService()

class NeroSessionService : VoiceInteractionSessionService() {
    override fun onNewSession(args: Bundle?): VoiceInteractionSession = NeroSession(this)
}

class NeroSession(context: Context) : VoiceInteractionSession(context) {
    override fun onShow(args: Bundle?, showFlags: Int) {
        super.onShow(args, showFlags)
        NeroApp.controller.startVoiceSession()
        hide() // a interface do Nero é o overlay próprio
    }
}

/**
 * Exigido pelo Android para um VoiceInteractionService ser elegível como assistente.
 * O Nero usa o reconhecedor do Google/Samsung (ou Vosk) diretamente, então este serviço só recusa.
 */
class NeroRecognitionService : RecognitionService() {
    override fun onStartListening(recognizerIntent: Intent?, listener: Callback?) {
        runCatching { listener?.error(SpeechRecognizer.ERROR_CLIENT) }
    }
    override fun onCancel(listener: Callback?) {}
    override fun onStopListening(listener: Callback?) {}
}

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED && NeroApp.settings.wakeWordEnabled) {
            // Android 14+ pode bloquear serviço de microfone no boot; nesse caso o usuário abre o app uma vez.
            runCatching { WakeWordService.start(context) }.onFailure { Log.w("Nero", "boot start", it) }
        }
    }
}
