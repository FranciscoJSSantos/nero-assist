package com.nero.assist.llm

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.util.UUID

/**
 * Cliente para qualquer endpoint /chat/completions no formato OpenAI:
 * Gemini (endpoint de compatibilidade), OpenRouter, Ollama, LM Studio e o servidor de API do Hermes Agent.
 */
class OpenAiCompatClient(
    private val baseUrl: String,
    private val apiKey: String,
    private val model: String,
) : LlmClient {

    override suspend fun chat(messages: List<ChatMsg>, tools: List<ToolSpec>): LlmReply = withContext(Dispatchers.IO) {
        val body = buildJsonObject {
            put("model", model)
            put("temperature", 0.3)
            put("messages", JsonArray(messages.map(::encode)))
            if (tools.isNotEmpty()) {
                put("tools", buildJsonArray {
                    tools.forEach { t ->
                        add(buildJsonObject {
                            put("type", "function")
                            put("function", buildJsonObject {
                                put("name", t.name)
                                put("description", t.description)
                                put("parameters", t.parameters)
                            })
                        })
                    }
                })
            }
        }
        val headers = buildMap {
            if (apiKey.isNotBlank()) put("Authorization", "Bearer $apiKey")
        }
        val raw = Http.post(Http.join(baseUrl, "chat/completions"), body.toString(), headers)
        val msg = Json.parseToJsonElement(raw).jsonObject["choices"]?.jsonArray?.firstOrNull()
            ?.jsonObject?.get("message")?.jsonObject
            ?: throw LlmException("Resposta inesperada: ${raw.take(300)}")

        val text = (msg["content"] as? JsonPrimitive)?.contentOrNull
        val calls = (msg["tool_calls"] as? JsonArray)?.map { el ->
            val o = el.jsonObject
            val fn = o["function"]!!.jsonObject
            ToolCall(
                id = (o["id"] as? JsonPrimitive)?.contentOrNull ?: "call_" + UUID.randomUUID().toString().take(8),
                name = fn["name"]!!.jsonPrimitive.content,
                argsJson = (fn["arguments"] as? JsonPrimitive)?.contentOrNull ?: fn["arguments"].toString(),
                extra = o["extra_content"],
            )
        }.orEmpty()
        LlmReply(text, calls)
    }

    private fun encode(m: ChatMsg): JsonObject = when (m) {
        is ChatMsg.System -> buildJsonObject { put("role", "system"); put("content", m.text) }
        is ChatMsg.User -> buildJsonObject { put("role", "user"); put("content", m.text) }
        is ChatMsg.Assistant -> buildJsonObject {
            put("role", "assistant")
            put("content", m.text ?: "")
            if (m.toolCalls.isNotEmpty()) {
                put("tool_calls", buildJsonArray {
                    m.toolCalls.forEach { c ->
                        add(buildJsonObject {
                            put("id", c.id)
                            put("type", "function")
                            c.extra?.let { put("extra_content", it) }
                            put("function", buildJsonObject {
                                put("name", c.name)
                                put("arguments", c.argsJson)
                            })
                        })
                    }
                })
            }
        }
        is ChatMsg.ToolResult -> buildJsonObject {
            put("role", "tool")
            put("tool_call_id", m.callId)
            put("name", m.name)
            put("content", m.content)
        }
    }
}
