package com.nero.assist.service

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import com.nero.assist.NeroApp
import com.nero.assist.R
import com.nero.assist.ui.AssistantActivity
import com.nero.assist.ui.MainActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Serviço em primeiro plano que fica escutando "Nero" (offline, Vosk). */
class WakeWordService : LifecycleService() {

    companion object {
        private const val NOTIF_ID = 42
        private const val ACTION_STOP = "com.nero.assist.STOP_WAKE"
        private val _running = MutableStateFlow(false)
        val running: StateFlow<Boolean> = _running

        fun start(ctx: Context) = ContextCompat.startForegroundService(ctx, Intent(ctx, WakeWordService::class.java))
        fun stop(ctx: Context) = ctx.stopService(Intent(ctx, WakeWordService::class.java))
    }

    private var listening = false

    override fun onCreate() {
        super.onCreate()
        val type = if (Build.VERSION.SDK_INT >= 30) ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else 0
        lastNotifText = "Diga \"${NeroApp.settings.wakeWord}\""
        ServiceCompat.startForeground(this, NOTIF_ID, notification(lastNotifText!!), type)
        _running.value = true
        NeroPower.refreshTile(this)
        AccessibilityGuard.ensureEnabled(this)

        lifecycleScope.launch {
            withContext(Dispatchers.IO) { runCatching { NeroApp.vosk.warmup() } }
            NeroApp.controller.wakePaused.collect { paused -> if (paused) pause() else resume() }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        if (intent?.action == ACTION_STOP) {
            NeroApp.settings.wakeWordEnabled = false
            stopSelf()
            NeroPower.refreshTile(this)
        }
        return START_STICKY
    }

    private fun resume() {
        if (listening) return
        if (!NeroApp.vosk.isModelReady()) {
            updateNotif("Baixe o modelo de voz no app do Nero")
            return
        }
        try {
            NeroApp.vosk.startWake(NeroApp.settings.wakeWord) {
                NeroApp.controller.startVoiceSession()
            }
            listening = true
            updateNotif("Diga \"${NeroApp.settings.wakeWord}\"")
        } catch (e: Exception) {
            Log.e("Nero", "wake start", e)
            updateNotif("Erro no microfone: ${e.message}")
        }
    }

    private fun pause() {
        if (!listening) return
        NeroApp.vosk.stopWake()
        listening = false
    }

    override fun onDestroy() {
        pause()
        _running.value = false
        NeroPower.refreshTile(this)
        super.onDestroy()
    }

    private var lastNotifText: String? = null

    private fun updateNotif(text: String) {
        if (text == lastNotifText) return // não re-notifica à toa (HyperOS apita a cada update)
        lastNotifText = text
        getSystemService(NotificationManager::class.java).notify(NOTIF_ID, notification(text))
    }

    private fun notification(text: String): Notification {
        val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        val talk = PendingIntent.getActivity(this, 1, Intent(this, AssistantActivity::class.java), flags)
        val open = PendingIntent.getActivity(this, 2, Intent(this, MainActivity::class.java), flags)
        val stop = PendingIntent.getService(this, 3, Intent(this, WakeWordService::class.java).setAction(ACTION_STOP), flags)
        return NotificationCompat.Builder(this, NeroApp.CHANNEL_WAKE)
            .setSmallIcon(R.drawable.ic_nero)
            .setContentTitle("Nero está ouvindo")
            .setContentText(text)
            .setContentIntent(open)
            .addAction(0, "Falar", talk)
            .addAction(0, "Dormir", stop)
            .setOngoing(true)
            .setSilent(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
    }
}
