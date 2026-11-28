package com.nero.assist.data

import android.content.Context
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive

enum class Provider(val label: String, val defaultBaseUrl: String, val defaultModel: String) {
    GEMINI(
        "Google Gemini",
        "https://generativelanguage.googleapis.com/v1beta/openai/",
        "gemini-flash-lite-latest",
    ),
    ANTHROPIC(
        "Anthropic Claude",
        "https://api.anthropic.com/",
        "claude-haiku-5-5",
    ),
    OPENAI_COMPAT(
        "OpenAI-compatível (Hermes / OpenRouter / Ollama)",
        "http://192.168.0.10:8642/v1/",
        "hermes-agent",
    ),
}

/** Configurações persistentes simples (SharedPreferences). */
class Settings(context: Context) {
    private val sp = context.getSharedPreferences("nero", Context.MODE_PRIVATE)

    var provider: Provider
        get() = runCatching { Provider.valueOf(sp.getString("provider", null)!!) }.getOrDefault(Provider.GEMINI)
        set(v) = sp.edit().putString("provider", v.name).apply()

    var apiKey: String
        get() = sp.getString("apiKey_${provider.name}", "") ?: ""
        set(v) = sp.edit().putString("apiKey_${provider.name}", v.trim()).apply()

    var baseUrl: String
        get() = sp.getString("baseUrl_${provider.name}", null)?.takeIf { it.isNotBlank() } ?: provider.defaultBaseUrl
        set(v) = sp.edit().putString("baseUrl_${provider.name}", v.trim()).apply()

    var model: String
        get() = sp.getString("model_${provider.name}", null)?.takeIf { it.isNotBlank() } ?: provider.defaultModel
        set(v) = sp.edit().putString("model_${provider.name}", v.trim()).apply()

    var wakeWord: String
        get() = sp.getString("wakeWord", "nero") ?: "nero"
        set(v) = sp.edit().putString("wakeWord", v.trim().lowercase()).apply()

    var wakeWordEnabled: Boolean
        get() = sp.getBoolean("wakeEnabled", false)
        set(v) = sp.edit().putBoolean("wakeEnabled", v).apply()

    /** Chave do Gemini (usada também para transcrever voz, mesmo se o cérebro for outro provedor). */
    val geminiKey: String get() = sp.getString("apiKey_GEMINI", "") ?: ""

    /** true = transcreve a voz com o Gemini (entende pt-BR + inglês); false = reconhecedor do Android. */
    var geminiStt: Boolean
        get() = sp.getBoolean("geminiStt", true)
        set(v) = sp.edit().putBoolean("geminiStt", v).apply()

    /** Analisa o uso e sugere memórias (sempre pergunta antes de guardar). */
    var learnEnabled: Boolean
        get() = sp.getBoolean("learnEnabled", true)
        set(v) = sp.edit().putBoolean("learnEnabled", v).apply()

    /** Fala "Pode falar, tô aqui" ao ser chamado. */
    var greetOnWake: Boolean
        get() = sp.getBoolean("greetOnWake", true)
        set(v) = sp.edit().putBoolean("greetOnWake", v).apply()

    var speechRate: Float
        get() = sp.getFloat("speechRate", 1.1f)
        set(v) = sp.edit().putFloat("speechRate", v).apply()

    /** Memória de preferências do usuário (ex.: player_musica = youtube_music). */
    fun preferences(): Map<String, String> {
        val raw = sp.getString("prefs", null) ?: return emptyMap()
        return runCatching {
            Json.parseToJsonElement(raw).let { it as JsonObject }
                .mapValues { it.value.jsonPrimitive.contentOrNull ?: "" }
        }.getOrDefault(emptyMap())
    }

    fun setPreference(key: String, value: String?) {
        val m = preferences().toMutableMap()
        if (value.isNullOrBlank()) m.remove(key) else m[key] = value
        sp.edit().putString("prefs", JsonObject(m.mapValues { JsonPrimitive(it.value) }).toString()).apply()
    }
}
