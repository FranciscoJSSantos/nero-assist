package com.nero.assist.tools

import android.accessibilityservice.AccessibilityService
import com.nero.assist.service.NeroAccessibilityService
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonObject

private const val ACC_OFF = "A acessibilidade do Nero está desligada. Peça ao usuário para ativá-la no app do Nero."

/** Palavras que indicam ação irreversível: qualquer toque nelas exige confirmação. */
private val RISKY = Regex(
    "(enviar|send|postar|publicar|post|comprar|buy|pagar|pay|pix|transferir|confirmar|confirm|" +
        "excluir|apagar|delete|remover|remove|desinstalar|uninstall|assinar|subscribe|finalizar|concluir pedido)",
    RegexOption.IGNORE_CASE,
)

class ReadScreenTool : Tool(
    "read_screen",
    "Lê os elementos visíveis da tela atual (textos, botões, campos) com números [id] para usar em tap/type_text. " +
        "Use para operar apps que não têm ferramenta própria.",
) {
    override suspend fun run(ctx: ToolContext, args: JsonObject): String {
        val acc = NeroAccessibilityService.instance ?: return ACC_OFF
        delay(400) // dá tempo da tela assentar após a última ação
        return acc.dumpScreen()
    }
}

class TapTool : Tool(
    "tap",
    "Toca em um elemento da tela pelo id retornado pelo read_screen. Leia a tela de novo depois para ver o resultado.",
    schema("id" to int("id do elemento"), required = listOf("id")),
) {
    override fun confirmation(ctx: ToolContext, args: JsonObject): String? {
        val label = NeroAccessibilityService.instance?.labelOf(args.i("id") ?: return null) ?: return null
        return if (RISKY.containsMatchIn(label)) "Posso tocar em \"${label.take(60)}\"?" else null
    }

    override suspend fun run(ctx: ToolContext, args: JsonObject): String {
        val acc = NeroAccessibilityService.instance ?: return ACC_OFF
        val id = args.i("id") ?: return "id inválido."
        return if (acc.click(id)) "Toquei no elemento $id." else "Não consegui tocar no $id (leia a tela de novo)."
    }
}

class TypeTextTool : Tool(
    "type_text",
    "Escreve texto em um campo editável (id do read_screen). Substitui o conteúdo do campo.",
    schema("id" to int("id do campo"), "text" to str("Texto"), required = listOf("id", "text")),
) {
    override suspend fun run(ctx: ToolContext, args: JsonObject): String {
        val acc = NeroAccessibilityService.instance ?: return ACC_OFF
        val id = args.i("id") ?: return "id inválido."
        return if (acc.setText(id, args.req("text"))) "Texto digitado." else "Não consegui digitar no campo $id."
    }
}

class ScrollTool : Tool(
    "scroll",
    "Rola a tela atual.",
    schema("direction" to str("Direção", listOf("down", "up")), required = listOf("direction")),
) {
    override suspend fun run(ctx: ToolContext, args: JsonObject): String {
        val acc = NeroAccessibilityService.instance ?: return ACC_OFF
        return if (acc.scroll(args.s("direction") != "up")) "Rolei." else "Não há o que rolar."
    }
}

class GlobalActionTool : Tool(
    "system_action",
    "Ações do sistema: voltar, tela inicial, apps recentes, abrir notificações, configurações rápidas, bloquear tela, print.",
    schema(
        "action" to str("Ação", listOf("back", "home", "recents", "notifications", "quick_settings", "lock_screen", "screenshot")),
        required = listOf("action"),
    ),
) {
    override suspend fun run(ctx: ToolContext, args: JsonObject): String {
        val acc = NeroAccessibilityService.instance ?: return ACC_OFF
        val action = when (args.req("action")) {
            "back" -> AccessibilityService.GLOBAL_ACTION_BACK
            "home" -> AccessibilityService.GLOBAL_ACTION_HOME
            "recents" -> AccessibilityService.GLOBAL_ACTION_RECENTS
            "notifications" -> AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS
            "quick_settings" -> AccessibilityService.GLOBAL_ACTION_QUICK_SETTINGS
            "lock_screen" -> AccessibilityService.GLOBAL_ACTION_LOCK_SCREEN
            "screenshot" -> AccessibilityService.GLOBAL_ACTION_TAKE_SCREENSHOT
            else -> return "Ação desconhecida."
        }
        return if (acc.global(action)) "Feito." else "Não consegui."
    }
}

class RememberTool : Tool(
    "remember",
    "Guarda algo na memória de longo prazo do usuário. Use quando ele pedir ('lembra que...', 'usa sempre...') " +
        "ou quando ele CORRIGIR você (ex.: 'não, a mãe é a Maria Souza' -> alias mae=Maria Souza).",
    schema(
        "kind" to str("Tipo", com.nero.assist.data.MemoryKind.all),
        "key" to str("Chave curta em snake_case, ex.: mae, player_musica, endereco_casa"),
        "value" to str("Valor"),
        required = listOf("kind", "key", "value"),
    ),
) {
    override suspend fun run(ctx: ToolContext, args: JsonObject): String {
        val item = ctx.memory.put(args.req("kind"), args.req("key"), args.req("value"), "user")
        return "Guardado: ${item.key} = ${item.value}."
    }
}

class ForgetTool : Tool(
    "forget",
    "Apaga da memória o que o usuário pedir para esquecer.",
    schema("query" to str("O que esquecer (chave ou trecho do valor)"), required = listOf("query")),
) {
    override suspend fun run(ctx: ToolContext, args: JsonObject): String {
        val removed = ctx.memory.forget(args.req("query"))
        return if (removed.isEmpty()) "Nada encontrado na memória com isso."
        else "Esquecido: ${removed.joinToString { it.key }}."
    }
}

class ListMemoriesTool : Tool(
    "list_memories",
    "Lista o que o Nero sabe sobre o usuário (quando ele perguntar 'o que você sabe sobre mim?').",
) {
    override suspend fun run(ctx: ToolContext, args: JsonObject): String {
        val items = ctx.memory.items.value
        return if (items.isEmpty()) "A memória está vazia."
        else items.joinToString("; ") { "${it.key}: ${it.value}" }
    }
}

object ToolRegistry {
    val all: List<Tool> = listOf(
        OpenAppTool(), ListAppsTool(),
        PlayMusicTool(), MediaControlTool(), VolumeTool(),
        CallTool(), SendSmsTool(), WhatsAppTool(), ShareTextTool(),
        AlarmTool(), TimerTool(), CalendarEventTool(),
        NavigateTool(), WebSearchTool(), OpenUrlTool(), FlashlightTool(),
        ReadScreenTool(), TapTool(), TypeTextTool(), ScrollTool(), GlobalActionTool(),
        ReadNotificationsTool(), ReplyNotificationTool(), ClearNotificationsTool(),
        SaveRoutineTool(), RunRoutineTool(), WeatherTool(), CalendarDayTool(), SetListeningTool(),
        RememberTool(), ForgetTool(), ListMemoriesTool(),
    )
    private val byName = all.associateBy { it.name }
    operator fun get(name: String) = byName[name]
}
