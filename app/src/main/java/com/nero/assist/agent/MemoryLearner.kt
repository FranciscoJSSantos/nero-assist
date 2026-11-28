package com.nero.assist.agent

import android.util.Log
import com.nero.assist.data.MemoryKind
import com.nero.assist.data.MemoryStore
import com.nero.assist.data.Settings
import com.nero.assist.data.Suggestion
import com.nero.assist.llm.ChatMsg
import com.nero.assist.llm.LlmClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Lê o diário de uso e propõe memórias (padrões que se repetem). Nada é salvo sem o usuário confirmar:
 * as propostas viram "sugestões pendentes" e o Nero pergunta no fim de uma conversa.
 */
class MemoryLearner(private val memory: MemoryStore, private val settings: Settings) {

    companion object {
        /** Só analisa depois de algumas ações novas (economiza chamadas). */
        private const val MIN_NEW_ACTIONS = 4
    }

    suspend fun maybeLearn() = withContext(Dispatchers.IO) {
        if (!settings.learnEnabled || memory.actionsSinceLearn < MIN_NEW_ACTIONS) return@withContext
        val actions = memory.recentActions(60)
        if (actions.size < MIN_NEW_ACTIONS) return@withContext
        try {
            val fmt = SimpleDateFormat("EEE HH:mm", Locale("pt", "BR"))
            val log = actions.joinToString("\n") {
                "${fmt.format(Date(it.ts))} | pedido: \"${it.request}\" | ${it.tool} ${it.args} | ${if (it.ok) "ok" else "falhou"}"
            }
            val known = memory.items.value.joinToString("\n") { "- ${it.key}: ${it.value}" }.ifEmpty { "(nada)" }
            val rejected = memory.knownKeys().joinToString(", ")

            val llm = LlmClient.from(settings)
            val reply = llm.chat(
                listOf(
                    ChatMsg.System(PROMPT),
                    ChatMsg.User("JÁ SABIDO:\n$known\n\nCHAVES A IGNORAR: $rejected\n\nDIÁRIO DE USO:\n$log"),
                ),
                emptyList(),
            )
            val suggestions = parse(reply.text.orEmpty())
            Log.i("Nero", "aprendiz: ${suggestions.size} sugestões")
            if (suggestions.isEmpty()) memory.resetLearnCounter() else memory.addSuggestions(suggestions)
        } catch (e: Exception) {
            Log.w("Nero", "aprendiz falhou", e)
        }
    }

    private fun parse(text: String): List<Suggestion> {
        val start = text.indexOf('['); val end = text.lastIndexOf(']')
        if (start < 0 || end <= start) return emptyList()
        return runCatching {
            (Json.parseToJsonElement(text.substring(start, end + 1)) as JsonArray).mapNotNull { el ->
                val o = el.jsonObject
                fun f(k: String) = o[k]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                val kind = f("kind").takeIf { it in MemoryKind.all } ?: return@mapNotNull null
                val s = Suggestion(kind, f("key"), f("value"), f("question"))
                s.takeIf { it.key.isNotBlank() && it.value.isNotBlank() && it.question.endsWith("?") }
            }.take(3)
        }.getOrDefault(emptyList())
    }

    private val PROMPT = """
        Você analisa o diário de uso de um assistente de voz e propõe MEMÓRIAS de longo prazo úteis.
        Proponha só padrões que aparecem pelo menos 3 vezes OU correções claras do usuário
        (ex.: pediu "Ana", depois corrigiu para "Ana Paula").

        Tipos:
        - alias: apelido -> nome real (key "mae", value "Maria Souza"; key "zap", value "WhatsApp")
        - preference: escolha recorrente (key "player_musica", value "youtube_music"; key "app_navegacao", value "waze")
        - routine: hábito com horário (key "alarme_dias_uteis", value "07:00 de segunda a sexta")
        - fact: fato estável sobre o usuário (key "artistas_favoritos", value "Kendrick Lamar, Twenty One Pilots")

        Regras:
        - NUNCA proponha conteúdo de mensagens, senhas, dados bancários, saúde ou documentos.
        - Não repita o que já é sabido nem chaves a ignorar.
        - A memória só serve para LEMBRAR. A pergunta nunca pode prometer agir sozinho, criar alarmes,
          editar contatos ou salvar na agenda. Use formas como "Quer que eu lembre disso?" / "Posso guardar isso?".
        - "question" é uma pergunta curta e natural em português, falada em voz alta, terminando com "?".
          Ex.: "Notei que você sempre toca música no YouTube Music. Quer que eu use ele por padrão?"
        - Para player de música use exatamente key "player_musica" e um destes valores:
          youtube_music, spotify, youtube, deezer, amazon_music, apple_music.
        - Se não houver nada relevante, responda [].

        Responda SOMENTE um array JSON, sem texto extra:
        [{"kind":"...","key":"snake_case","value":"...","question":"...?"}]
    """.trimIndent()
}
