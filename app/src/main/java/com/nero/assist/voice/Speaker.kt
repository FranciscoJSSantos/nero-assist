package com.nero.assist.voice

import android.content.Context
import android.media.AudioManager
import android.media.ToneGenerator
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.suspendCancellableCoroutine
import java.util.Locale
import java.util.UUID
import kotlin.coroutines.resume

/** Voz do Nero (TTS do sistema em pt-BR). */
class Speaker(context: Context) {
    private val ready = CompletableDeferred<Boolean>()
    private val tts: TextToSpeech = TextToSpeech(context.applicationContext) { status ->
        ready.complete(status == TextToSpeech.SUCCESS)
    }
    private val tone = runCatching { ToneGenerator(AudioManager.STREAM_MUSIC, 70) }.getOrNull()

    var rate: Float = 1.1f
    var onWord: () -> Unit = {}

    suspend fun speak(text: String) {
        if (text.isBlank() || !ready.await()) return
        tts.language = Locale("pt", "BR")
        tts.setSpeechRate(rate)
        val id = UUID.randomUUID().toString()
        suspendCancellableCoroutine { cont ->
            tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {}
                override fun onRangeStart(utteranceId: String?, start: Int, end: Int, frame: Int) { onWord() }
                override fun onDone(utteranceId: String?) { if (utteranceId == id && cont.isActive) cont.resume(Unit) }
                @Deprecated("deprecated") override fun onError(utteranceId: String?) { if (cont.isActive) cont.resume(Unit) }
                override fun onError(utteranceId: String?, errorCode: Int) { if (cont.isActive) cont.resume(Unit) }
            })
            tts.speak(clean(text), TextToSpeech.QUEUE_FLUSH, null, id)
            cont.invokeOnCancellation { tts.stop() }
        }
    }

    fun stop() = tts.stop()

    /** Bip curto indicando "estou ouvindo". */
    fun beep() { tone?.startTone(ToneGenerator.TONE_PROP_BEEP, 120) }

    /** Remove markdown/emoji que o TTS leria em voz alta. */
    private fun clean(t: String) = t.replace(Regex("[*_#`>]+"), "")
        .replace(Regex("[\\p{So}\\p{Cn}]"), "")
        .trim()
}
