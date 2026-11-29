package com.nero.assist.llm

import com.nero.assist.data.Provider
import com.nero.assist.data.Settings
import kotlinx.serialization.json.JsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit

/** [extra] guarda metadados do provedor (ex.: thought_signature do Gemini 3) que precisam voltar no histórico. */
data class ToolCall(val id: String, val name: String, val argsJson: String, val extra: kotlinx.serialization.json.JsonElement? = null)

sealed class ChatMsg {
    data class System(val text: String) : ChatMsg()
    data class User(val text: String) : ChatMsg()
    data class Assistant(val text: String?, val toolCalls: List<ToolCall> = emptyList()) : ChatMsg()
    data class ToolResult(val callId: String, val name: String, val content: String) : ChatMsg()
}

data class ToolSpec(val name: String, val description: String, val parameters: JsonObject)

data class LlmReply(val text: String?, val toolCalls: List<ToolCall>)

class LlmException(msg: String) : Exception(msg)

interface LlmClient {
    suspend fun chat(messages: List<ChatMsg>, tools: List<ToolSpec>): LlmReply

    companion object {
        fun from(settings: Settings): LlmClient {
            val key = settings.apiKey
            if (key.isBlank() && settings.provider != Provider.OPENAI_COMPAT) {
                throw LlmException("Configure a chave de API do ${settings.provider.label} no app do Nero.")
            }
            return when (settings.provider) {
                Provider.ANTHROPIC -> AnthropicClient(settings.baseUrl, key, settings.model)
                Provider.GEMINI, Provider.OPENAI_COMPAT -> OpenAiCompatClient(settings.baseUrl, key, settings.model)
            }
        }
    }
}

internal object Http {
    val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .build()

    private val JSON = "application/json; charset=utf-8".toMediaType()

    /** GET simples (APIs públicas sem chave, ex.: clima). */
    fun get(url: String): String {
        val req = Request.Builder().url(url).get().build()
        client.newCall(req).execute().use { r ->
            val body = r.body?.string().orEmpty()
            if (!r.isSuccessful) throw java.io.IOException("HTTP ${r.code}")
            return body
        }
    }

    fun post(url: String, body: String, headers: Map<String, String>): String {
        val req = Request.Builder().url(url).post(body.toRequestBody(JSON)).apply {
            headers.forEach { (k, v) -> header(k, v) }
        }.build()
        var lastError = ""
        repeat(3) { attempt ->
            try {
                client.newCall(req).execute().use { resp ->
                    val text = resp.body?.string().orEmpty()
                    if (resp.isSuccessful) return text
                    lastError = "HTTP ${resp.code}: ${text.take(400)}"
                    // 429/5xx = sobrecarga temporária: tenta de novo
                    if (resp.code != 429 && resp.code < 500) throw LlmException(lastError)
                }
            } catch (e: java.io.IOException) {
                lastError = "rede: ${e.message}"
            }
            Thread.sleep(700L * (attempt + 1))
        }
        throw LlmException(lastError)
    }

    fun join(base: String, path: String) = base.trimEnd('/') + "/" + path.trimStart('/')
}
