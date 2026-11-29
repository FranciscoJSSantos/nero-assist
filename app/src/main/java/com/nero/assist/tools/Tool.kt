package com.nero.assist.tools

import android.content.Context
import com.nero.assist.data.Settings
import com.nero.assist.llm.ToolSpec
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

class ToolContext(val app: Context, val settings: Settings, val memory: com.nero.assist.data.MemoryStore)

/**
 * Uma ferramenta que o "cérebro" (LLM) pode chamar.
 * Se [confirmation] devolver um texto, o Nero pergunta ao usuário e só executa com um "sim".
 */
abstract class Tool(
    val name: String,
    val description: String,
    val parameters: JsonObject = schema(),
) {
    open fun confirmation(ctx: ToolContext, args: JsonObject): String? = null
    abstract suspend fun run(ctx: ToolContext, args: JsonObject): String

    fun spec() = ToolSpec(name, description, parameters)
}

// ---------- Mini DSL de JSON Schema ----------

fun schema(vararg props: Pair<String, JsonObject>, required: List<String> = emptyList()): JsonObject =
    buildJsonObject {
        put("type", "object")
        put("properties", JsonObject(props.toMap()))
        put("required", JsonArray(required.map { JsonPrimitive(it) }))
    }

fun str(desc: String, enum: List<String>? = null): JsonObject = buildJsonObject {
    put("type", "string")
    put("description", desc)
    if (enum != null) put("enum", JsonArray(enum.map { JsonPrimitive(it) }))
}

fun arr(desc: String): JsonObject = buildJsonObject {
    put("type", "array")
    put("description", desc)
    put("items", buildJsonObject { put("type", "string") })
}

fun int(desc: String): JsonObject = buildJsonObject { put("type", "integer"); put("description", desc) }
fun bool(desc: String): JsonObject = buildJsonObject { put("type", "boolean"); put("description", desc) }

// ---------- Leitura de argumentos ----------

fun JsonObject.s(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
fun JsonObject.i(key: String): Int? = (this[key] as? JsonPrimitive)?.let { it.intOrNull ?: it.contentOrNull?.toDoubleOrNull()?.toInt() }
fun JsonObject.b(key: String): Boolean? = (this[key] as? JsonPrimitive)?.let { it.booleanOrNull ?: it.contentOrNull?.toBooleanStrictOrNull() }
fun JsonObject.req(key: String): String = s(key) ?: throw IllegalArgumentException("Parâmetro obrigatório ausente: $key")

@Suppress("unused")
fun JsonElement?.asObj(): JsonObject = this as? JsonObject ?: JsonObject(emptyMap())
