package com.nero.assist.llm

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/** Cliente nativo da Messages API da Anthropic (Claude) com tool use. */
class AnthropicClient(
    private val baseUrl: String,
    private val apiKey: String,
    private val model: String,
) : LlmClient {

    override suspend fun chat(messages: List<ChatMsg>, tools: List<ToolSpec>): LlmReply = withContext(Dispatchers.IO) {
        val system = messages.filterIsInstance<ChatMsg.System>().joinToString("\n\n") { it.text }
        val body = buildJsonObject {
            put("model", model)
            put("max_tokens", 1024)
            put("system", system)
            put("messages", JsonArray(encodeMessages(messages.filterNot { it is ChatMsg.System })))
            if (tools.isNotEmpty()) {
                put("tools", buildJsonArray {
                    tools.forEach { t ->
                        add(buildJsonObject {
                            put("name", t.name)
                            put("description", t.description)
                            put("input_schema", t.parameters)
                        })
                    }
                })
            }
        }
        val raw = Http.post(
            Http.join(baseUrl, "v1/messages"), body.toString(),
            mapOf("x-api-key" to apiKey, "anthropic-version" to "2023-06-01"),
        )
        val content = Json.parseToJsonElement(raw).jsonObject["content"]?.jsonArray
            ?: throw LlmException("Resposta inesperada: ${raw.take(300)}")
        val text = StringBuilder()
        val calls = mutableListOf<ToolCall>()
        content.forEach { el ->
            val b = el.jsonObject
            when (b["type"]?.jsonPrimitive?.content) {
                "text" -> text.append(b["text"]!!.jsonPrimitive.content)
                "tool_use" -> calls += ToolCall(
                    b["id"]!!.jsonPrimitive.content,
                    b["name"]!!.jsonPrimitive.content,
                    b["input"].toString(),
                )
            }
        }
        LlmReply(text.toString().ifBlank { null }, calls)
    }

    /** Converte o histórico interno; resultados de ferramentas consecutivos viram uma única mensagem "user". */
    private fun encodeMessages(msgs: List<ChatMsg>): List<JsonElement> {
        val out = mutableListOf<JsonObject>()
        val pendingResults = mutableListOf<JsonObject>()
        fun flush() {
            if (pendingResults.isNotEmpty()) {
                out += buildJsonObject { put("role", "user"); put("content", JsonArray(pendingResults.toList())) }
                pendingResults.clear()
            }
        }
        for (m in msgs) {
            when (m) {
                is ChatMsg.ToolResult -> pendingResults += buildJsonObject {
                    put("type", "tool_result")
                    put("tool_use_id", m.callId)
                    put("content", m.content)
                }
                is ChatMsg.User -> { flush(); out += buildJsonObject { put("role", "user"); put("content", m.text) } }
                is ChatMsg.Assistant -> {
                    flush()
                    out += buildJsonObject {
                        put("role", "assistant")
                        put("content", buildJsonArray {
                            if (!m.text.isNullOrBlank()) add(buildJsonObject { put("type", "text"); put("text", m.text) })
                            m.toolCalls.forEach { c ->
                                add(buildJsonObject {
                                    put("type", "tool_use")
                                    put("id", c.id)
                                    put("name", c.name)
                                    put("input", runCatching { Json.parseToJsonElement(c.argsJson) }
                                        .getOrDefault(JsonObject(emptyMap())))
                                })
                            }
                        })
                    }
                }
                is ChatMsg.System -> Unit
            }
        }
        flush()
        return out
    }
}
