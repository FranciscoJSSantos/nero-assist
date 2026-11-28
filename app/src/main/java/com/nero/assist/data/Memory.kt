package com.nero.assist.data

import android.content.Context
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.io.File
import java.text.Normalizer
import java.util.UUID

/** Tipos de memória. */
object MemoryKind {
    const val ALIAS = "alias"            // "mãe" = Maria Souza; "zap" = WhatsApp
    const val PREFERENCE = "preference"  // player_musica = youtube_music
    const val FACT = "fact"              // cidade = Recife
    const val ROUTINE = "routine"        // alarme 7h em dias úteis
    val all = listOf(ALIAS, PREFERENCE, FACT, ROUTINE)
}

@Serializable
data class MemoryItem(
    val id: String = UUID.randomUUID().toString().take(8),
    val kind: String,
    val key: String,
    val value: String,
    /** "user" = você pediu; "learned" = o Nero notou e você confirmou */
    val source: String,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
)

/** Algo que o Nero notou e ainda vai perguntar se pode guardar. */
@Serializable
data class Suggestion(val kind: String, val key: String, val value: String, val question: String)

/** Uma ação executada (diário de uso). Conteúdo de mensagens é ocultado. */
@Serializable
data class ActionEntry(val ts: Long, val request: String, val tool: String, val args: String, val ok: Boolean)

@Serializable
private data class MemoryFile(
    val items: List<MemoryItem> = emptyList(),
    val pending: List<Suggestion> = emptyList(),
    /** chaves que você recusou: não pergunta de novo */
    val rejected: List<String> = emptyList(),
    val actionsSinceLearn: Int = 0,
    val lastAskAt: Long = 0,
)

/**
 * Memória de longo prazo do Nero. Tudo fica no armazenamento privado do app (fora de backup).
 * - memory.json: fatos confirmados + sugestões pendentes
 * - actions.jsonl: diário das últimas ações (para o aprendiz detectar padrões)
 */
class MemoryStore(context: Context, legacy: Settings? = null) {

    private val file = File(context.filesDir, "memory.json")
    private val logFile = File(context.filesDir, "actions.jsonl")
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    private var data: MemoryFile = load()
    private val _items = MutableStateFlow(data.items)
    val items: StateFlow<List<MemoryItem>> = _items

    init {
        // Migra as preferências da versão antiga (remember_preference).
        if (legacy != null && data.items.isEmpty()) {
            legacy.preferences().forEach { (k, v) -> put(MemoryKind.PREFERENCE, k, v, "user") }
        }
    }

    private fun load(): MemoryFile = runCatching { json.decodeFromString<MemoryFile>(file.readText()) }
        .getOrDefault(MemoryFile())

    @Synchronized
    private fun save(transform: (MemoryFile) -> MemoryFile) {
        data = transform(data)
        runCatching {
            val tmp = File(file.parentFile, "memory.json.tmp")
            tmp.writeText(json.encodeToString(MemoryFile.serializer(), data))
            tmp.renameTo(file)
        }.onFailure { Log.e("Nero", "salvar memória", it) }
        _items.value = data.items
    }

    // ---------------- Fatos ----------------

    fun get(key: String): String? = data.items.firstOrNull { it.key == normKey(key) }?.value

    fun put(kind: String, key: String, value: String, source: String): MemoryItem {
        val k = normKey(key)
        val kd = if (kind in MemoryKind.all) kind else MemoryKind.FACT
        val existing = data.items.firstOrNull { it.key == k }
        val item = existing?.copy(kind = kd, value = value.trim(), updatedAt = System.currentTimeMillis())
            ?: MemoryItem(kind = kd, key = k, value = value.trim(), source = source)
        save { d ->
            d.copy(
                items = d.items.filterNot { it.key == k } + item,
                pending = d.pending.filterNot { it.key == k },
                rejected = d.rejected - k,
            )
        }
        return item
    }

    fun delete(id: String) = save { d -> d.copy(items = d.items.filterNot { it.id == id }) }

    /** Esquece itens cuja chave ou valor batem com [query]. */
    fun forget(query: String): List<MemoryItem> {
        val q = norm(query)
        val hits = data.items.filter { norm(it.key).contains(q) || norm(it.value).contains(q) || q.contains(norm(it.key)) }
        if (hits.isNotEmpty()) save { d -> d.copy(items = d.items - hits.toSet()) }
        return hits
    }

    fun clearAll() {
        save { MemoryFile() }
        runCatching { logFile.writeText("") }
    }

    /** Bloco injetado no prompt do agente (limitado para não inflar o contexto). */
    fun promptBlock(max: Int = 40): String {
        val list = data.items.sortedByDescending { it.updatedAt }.take(max)
        if (list.isEmpty()) return "nada ainda"
        return list.joinToString("\n") { "- [${it.kind}] ${it.key}: ${it.value}" }
    }

    // ---------------- Diário de ações ----------------

    /** Campos com conteúdo pessoal que NÃO vão para o diário (só o tamanho). */
    private val redacted = setOf("message", "text")

    fun logAction(request: String, tool: String, args: JsonObject, ok: Boolean) {
        if (tool in setOf("read_screen", "list_memories")) return
        val safeArgs = JsonObject(args.mapValues { (k, v) ->
            if (k in redacted) JsonPrimitive("<${(v as? JsonPrimitive)?.contentOrNull?.length ?: 0} caracteres>") else v
        })
        val entry = ActionEntry(System.currentTimeMillis(), request.take(120), tool, safeArgs.toString().take(300), ok)
        synchronized(this) {
            runCatching {
                logFile.appendText(json.encodeToString(ActionEntry.serializer(), entry) + "\n")
                trimLog()
            }
        }
        save { d -> d.copy(actionsSinceLearn = d.actionsSinceLearn + 1) }
    }

    fun recentActions(n: Int = 60): List<ActionEntry> = runCatching {
        logFile.readLines().takeLast(n).mapNotNull { runCatching { json.decodeFromString<ActionEntry>(it) }.getOrNull() }
    }.getOrDefault(emptyList())

    fun actionCount(): Int = runCatching { logFile.readLines().size }.getOrDefault(0)

    fun clearLog() = synchronized(this) { runCatching { logFile.writeText("") } }

    private fun trimLog() {
        val lines = logFile.readLines()
        if (lines.size > 600) logFile.writeText(lines.takeLast(400).joinToString("\n", postfix = "\n"))
    }

    // ---------------- Aprendizado ----------------

    val actionsSinceLearn get() = data.actionsSinceLearn
    val pending get() = data.pending

    fun knownKeys(): Set<String> = (data.items.map { it.key } + data.rejected + data.pending.map { it.key }).toSet()

    fun addSuggestions(list: List<Suggestion>) = save { d ->
        val known = knownKeys()
        val fresh = list.map { it.copy(key = normKey(it.key)) }.filter { it.key !in known && it.value.isNotBlank() }
        d.copy(pending = (d.pending + fresh).takeLast(6), actionsSinceLearn = 0)
    }

    fun resetLearnCounter() = save { it.copy(actionsSinceLearn = 0) }

    /** Próxima sugestão a perguntar (no máximo uma a cada [intervalMs]). */
    fun nextSuggestion(intervalMs: Long = 20 * 60_000): Suggestion? {
        if (System.currentTimeMillis() - data.lastAskAt < intervalMs) return null
        return data.pending.firstOrNull()
    }

    fun answerSuggestion(s: Suggestion, accepted: Boolean) {
        if (accepted) put(s.kind, s.key, s.value, "learned")
        save { d ->
            d.copy(
                pending = d.pending.filterNot { it.key == s.key },
                rejected = if (accepted) d.rejected else (d.rejected + s.key).takeLast(100),
                lastAskAt = System.currentTimeMillis(),
            )
        }
    }

    companion object {
        fun norm(s: String): String = Normalizer.normalize(s.lowercase().trim(), Normalizer.Form.NFD)
            .replace(Regex("\\p{Mn}+"), "")

        fun normKey(s: String): String = norm(s).replace(Regex("[^a-z0-9]+"), "_").trim('_').take(48)
    }
}
