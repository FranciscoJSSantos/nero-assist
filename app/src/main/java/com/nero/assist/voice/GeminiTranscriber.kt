package com.nero.assist.voice

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.util.Base64
import android.util.Log
import com.nero.assist.llm.Http
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.coroutines.coroutineContext
import kotlin.math.sqrt

/**
 * Grava a fala (com detecção simples de silêncio) e pede ao Gemini para transcrever.
 * Entende português e inglês misturados ("toca Humble do Kendrick Lamar").
 */
class GeminiTranscriber(private val apiKey: () -> String, private val model: () -> String) {

    companion object {
        private const val RATE = 16000
        private const val MAX_MS = 12_000
        private const val NO_SPEECH_MS = 6_000
        private const val END_SILENCE_MS = 1_100
        private const val BASE = "https://generativelanguage.googleapis.com/v1beta/models/"
    }

    @SuppressLint("MissingPermission")
    suspend fun listen(onLevel: (Float) -> Unit, onPartial: (String) -> Unit): SpeechInput.Result {
        val pcm = withContext(Dispatchers.IO) { record(onLevel) } ?: return SpeechInput.Result.Silence
        onPartial("…")
        return withContext(Dispatchers.IO) {
            try {
                val text = transcribe(pcm)
                if (text.isBlank()) SpeechInput.Result.Silence else SpeechInput.Result.Text(text)
            } catch (e: Exception) {
                Log.e("Nero", "gemini stt", e)
                SpeechInput.Result.Error("transcrição: ${e.message?.take(120)}")
            }
        }
    }

    /** Grava até detectar o fim da fala. Retorna null se ninguém falou. */
    @SuppressLint("MissingPermission")
    private suspend fun record(onLevel: (Float) -> Unit): ByteArray? {
        val minBuf = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val rec = AudioRecord(
            MediaRecorder.AudioSource.VOICE_RECOGNITION, RATE,
            AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(minBuf, RATE),
        )
        if (rec.state != AudioRecord.STATE_INITIALIZED) { rec.release(); throw IllegalStateException("microfone ocupado") }
        val out = ByteArrayOutputStream()
        val frame = ShortArray(RATE / 20) // 50 ms
        val bytes = ByteBuffer.allocate(frame.size * 2).order(ByteOrder.LITTLE_ENDIAN)
        var elapsed = 0; var speechMs = 0; var silenceMs = 0; var started = false
        var noise = 300.0 // estimativa do ruído de fundo
        try {
            rec.startRecording()
            while (elapsed < MAX_MS) {
                coroutineContext.ensureActive()
                val n = rec.read(frame, 0, frame.size)
                if (n <= 0) continue
                var sum = 0.0
                for (i in 0 until n) sum += frame[i] * frame[i].toDouble()
                val rms = sqrt(sum / n)
                onLevel(((rms - noise) / 3000.0).coerceIn(0.0, 1.0).toFloat())
                val loud = rms > maxOf(noise * 2.8, 700.0)
                if (!started && !loud) noise = noise * 0.9 + rms * 0.1

                bytes.clear(); for (i in 0 until n) bytes.putShort(frame[i])
                // mantém ~300 ms antes da fala começar
                if (started) out.write(bytes.array(), 0, n * 2)
                else { preRoll.addLast(bytes.array().copyOf(n * 2)); while (preRoll.size > 6) preRoll.removeFirst() }

                elapsed += 50
                if (loud) {
                    if (!started) { started = true; preRoll.forEach { out.write(it) }; preRoll.clear() }
                    speechMs += 50; silenceMs = 0
                } else if (started) {
                    silenceMs += 50
                    if (silenceMs >= END_SILENCE_MS && speechMs >= 250) break
                }
                if (!started && elapsed >= NO_SPEECH_MS) return null
            }
        } finally {
            runCatching { rec.stop() }; rec.release(); onLevel(0f); preRoll.clear()
        }
        return if (speechMs >= 250) out.toByteArray() else null
    }

    private val preRoll = ArrayDeque<ByteArray>()

    private fun transcribe(pcm: ByteArray): String {
        val wav = Base64.encodeToString(wav(pcm), Base64.NO_WRAP)
        val body = buildJsonObject {
            put("contents", buildJsonArray {
                add(buildJsonObject {
                    put("role", "user")
                    put("parts", buildJsonArray {
                        add(buildJsonObject {
                            put("text",
                                "Transcreva exatamente o que a pessoa disse neste áudio. A fala é em português do Brasil, " +
                                    "mas pode conter palavras, nomes de músicas, artistas ou apps em inglês: escreva-os na " +
                                    "grafia original em inglês (ex.: 'toca Humble do Kendrick Lamar'). " +
                                    "Responda SOMENTE com a transcrição, sem aspas. Se não houver fala, responda vazio.")
                        })
                        add(buildJsonObject {
                            put("inline_data", buildJsonObject { put("mime_type", "audio/wav"); put("data", wav) })
                        })
                    })
                })
            })
            put("generationConfig", buildJsonObject { put("temperature", 0) })
        }
        val raw = Http.post(BASE + model() + ":generateContent", body.toString(), mapOf("x-goog-api-key" to apiKey()))
        return Json.parseToJsonElement(raw).jsonObject["candidates"]?.jsonArray?.firstOrNull()
            ?.jsonObject?.get("content")?.jsonObject?.get("parts")?.jsonArray
            ?.joinToString("") { it.jsonObject["text"]?.jsonPrimitive?.contentOrNull.orEmpty() }
            ?.trim()?.trim('"') ?: ""
    }

    private fun wav(pcm: ByteArray): ByteArray {
        val b = ByteBuffer.allocate(44 + pcm.size).order(ByteOrder.LITTLE_ENDIAN)
        b.put("RIFF".toByteArray()); b.putInt(36 + pcm.size); b.put("WAVE".toByteArray())
        b.put("fmt ".toByteArray()); b.putInt(16); b.putShort(1); b.putShort(1)
        b.putInt(RATE); b.putInt(RATE * 2); b.putShort(2); b.putShort(16)
        b.put("data".toByteArray()); b.putInt(pcm.size); b.put(pcm)
        return b.array()
    }
}
