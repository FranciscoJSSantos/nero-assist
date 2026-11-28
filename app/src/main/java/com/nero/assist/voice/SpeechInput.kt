package com.nero.assist.voice

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognitionService
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume

/**
 * Reconhecimento de fala "frase inteira" (pt-BR).
 *
 * Importante: ao virar assistente padrão, o Android pode apontar o reconhecedor padrão para o
 * serviço "fake" do próprio Nero. Por isso escolhemos explicitamente um serviço de terceiros
 * (Google, Samsung...). Se não houver nenhum, caímos no Vosk offline.
 */
class SpeechInput(
    private val context: Context,
    private val vosk: VoskEngine,
    private val settings: com.nero.assist.data.Settings,
) {
    private val gemini = GeminiTranscriber(
        apiKey = { settings.geminiKey },
        model = { if (settings.provider == com.nero.assist.data.Provider.GEMINI) settings.model else "gemini-flash-lite-latest" },
    )

    private fun useGemini() = settings.geminiStt && settings.geminiKey.isNotBlank()

    sealed class Result {
        /** [alternatives]: outras hipóteses do reconhecedor (ajudam a IA a acertar nomes em inglês). */
        data class Text(val text: String, val alternatives: List<String> = emptyList()) : Result()
        data object Silence : Result()
        data class Error(val message: String) : Result()
    }

    private val preferred = listOf(
        "com.google.android.as",                  // reconhecimento on-device (Pixel/Android 12+)
        "com.google.android.googlequicksearchbox",
        "com.google.android.tts",
        "com.samsung.android.bixby.agent",
        "com.samsung.android.svoiceime",
    )

    fun recognizerComponent(): ComponentName? {
        val services = context.packageManager.queryIntentServices(Intent(RecognitionService.SERVICE_INTERFACE), 0)
            .map { ComponentName(it.serviceInfo.packageName, it.serviceInfo.name) }
            .filter { it.packageName != context.packageName }
        return preferred.firstNotNullOfOrNull { p -> services.firstOrNull { it.packageName == p } } ?: services.firstOrNull()
    }

    fun engineName(): String = if (useGemini()) "Gemini (pt-BR + inglês)" else recognizerComponent()?.packageName ?: "Vosk (offline)"

    suspend fun listen(onPartial: (String) -> Unit = {}, onLevel: (Float) -> Unit = {}): Result {
        if (useGemini()) {
            val g = gemini.listen(onLevel, onPartial)
            if (g !is Result.Error) return g
            Log.w("Nero", "Gemini STT falhou (${g.message}); usando reconhecedor do Android")
        }
        val comp = recognizerComponent()
        if (comp == null) return vosk.transcribeOnce(onPartial)
        val r = listenAndroid(comp, onPartial, onLevel)
        // Serviço quebrado/indisponível (ex.: app Google desativado) -> fallback offline.
        if (r is Result.Error && vosk.isModelReady()) {
            Log.w("Nero", "SpeechRecognizer falhou (${r.message}); usando Vosk")
            return vosk.transcribeOnce(onPartial)
        }
        return r
    }

    private suspend fun listenAndroid(comp: ComponentName, onPartial: (String) -> Unit, onLevel: (Float) -> Unit): Result =
        withContext(Dispatchers.Main) {
            suspendCancellableCoroutine { cont ->
                val sr = SpeechRecognizer.createSpeechRecognizer(context, comp)
                fun finish(res: Result) {
                    if (cont.isActive) cont.resume(res)
                    runCatching { sr.destroy() }
                }
                sr.setRecognitionListener(object : RecognitionListener {
                    override fun onReadyForSpeech(params: Bundle?) {}
                    override fun onBeginningOfSpeech() {}
                    override fun onRmsChanged(rmsdB: Float) { onLevel(((rmsdB + 2f) / 12f).coerceIn(0f, 1f)) }
                    override fun onBufferReceived(buffer: ByteArray?) {}
                    override fun onEndOfSpeech() {}
                    override fun onEvent(eventType: Int, params: Bundle?) {}
                    override fun onPartialResults(partialResults: Bundle?) {
                        partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                            ?.firstOrNull()?.let(onPartial)
                    }
                    override fun onResults(results: Bundle?) {
                        val all = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty()
                        val t = all.firstOrNull()
                        finish(if (t.isNullOrBlank()) Result.Silence else Result.Text(t, all.drop(1).take(3)))
                    }
                    override fun onError(error: Int) {
                        finish(
                            when (error) {
                                SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> Result.Silence
                                else -> Result.Error("código $error")
                            },
                        )
                    }
                })
                val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                    .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                    .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "pt-BR")
                    .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                    .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 4)
                    .apply {
                        if (android.os.Build.VERSION.SDK_INT >= 34) {
                            // troca automática pt-BR <-> inglês no meio da frase
                            putExtra(RecognizerIntent.EXTRA_ENABLE_LANGUAGE_SWITCH, RecognizerIntent.LANGUAGE_SWITCH_BALANCED)
                            putStringArrayListExtra(
                                RecognizerIntent.EXTRA_LANGUAGE_SWITCH_ALLOWED_LANGUAGES, arrayListOf("pt-BR", "en-US"),
                            )
                        }
                    }
                    .putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1500L)
                    .putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, context.packageName)
                sr.startListening(intent)
                cont.invokeOnCancellation {
                    android.os.Handler(context.mainLooper).post { runCatching { sr.cancel(); sr.destroy() } }
                }
            }
        }
}
