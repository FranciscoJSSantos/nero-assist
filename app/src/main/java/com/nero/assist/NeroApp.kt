package com.nero.assist

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import com.nero.assist.agent.Agent
import com.nero.assist.agent.AssistantController
import com.nero.assist.data.Settings
import com.nero.assist.voice.SpeechInput
import com.nero.assist.voice.Speaker
import com.nero.assist.voice.VoskEngine

class NeroApp : Application() {

    companion object {
        lateinit var instance: NeroApp
            private set
        const val CHANNEL_WAKE = "nero_wake_silent"

        val settings get() = instance.settings
        val vosk get() = instance.vosk
        val speech get() = instance.speech
        val controller get() = instance.controller
        val memory get() = instance.memory
    }

    val settings by lazy { Settings(this) }
    val vosk by lazy { VoskEngine(this) }
    val speech by lazy { SpeechInput(this, vosk, settings) }
    private val speaker by lazy { Speaker(this) }
    val memory by lazy { com.nero.assist.data.MemoryStore(this, settings) }
    private val learner by lazy { com.nero.assist.agent.MemoryLearner(memory, settings) }
    private val agent by lazy { Agent(this, settings, memory) }
    val controller by lazy { AssistantController(this, settings, speech, speaker, agent, memory, learner) }

    override fun onCreate() {
        super.onCreate()
        instance = this
        com.nero.assist.service.AccessibilityGuard.ensureEnabled(this)
        getSystemService(NotificationManager::class.java).deleteNotificationChannel("nero_wake") // canal antigo (barulhento)
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL_WAKE, "Nero ouvindo", NotificationManager.IMPORTANCE_MIN).apply {
                setSound(null, null)
                enableVibration(false)
                description = "Mantém o Nero escutando a palavra de ativação"
                setShowBadge(false)
            },
        )
    }
}
