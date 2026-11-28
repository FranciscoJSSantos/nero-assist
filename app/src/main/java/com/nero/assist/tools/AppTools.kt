package com.nero.assist.tools

import android.app.SearchManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.Uri
import android.provider.AlarmClock
import android.provider.CalendarContract
import android.provider.MediaStore
import android.view.KeyEvent
import com.nero.assist.service.NeroAccessibilityService
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonObject
import java.time.LocalDateTime
import java.time.ZoneId

internal fun launch(ctx: Context, intent: Intent): Boolean = try {
    ctx.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    true
} catch (e: ActivityNotFoundException) {
    false
} catch (e: SecurityException) {
    false
}

// ======================= Apps =======================

class OpenAppTool : Tool(
    "open_app",
    "Abre um aplicativo instalado pelo nome (ex.: WhatsApp, Instagram, Câmera, Configurações).",
    schema("app_name" to str("Nome do app como o usuário falou"), required = listOf("app_name")),
) {
    override suspend fun run(ctx: ToolContext, args: JsonObject): String {
        val name = args.req("app_name")
        val (best, similar) = AppResolver.find(ctx.app, name)
        if (best == null) return "App \"$name\" não encontrado. Parecidos instalados: ${similar.joinToString { it.label }}."
        val intent = ctx.app.packageManager.getLaunchIntentForPackage(best.pkg)
            ?: return "O app ${best.label} não pode ser aberto diretamente."
        return if (launch(ctx.app, intent)) "Abri o ${best.label}." else "Falha ao abrir ${best.label}."
    }
}

class ListAppsTool : Tool(
    "list_apps",
    "Lista os apps instalados (use só quando precisar descobrir o nome exato de um app).",
    schema("filter" to str("Texto opcional para filtrar")),
) {
    override suspend fun run(ctx: ToolContext, args: JsonObject): String {
        val f = args.s("filter")?.let(Text::norm)
        val apps = AppResolver.apps(ctx.app, refresh = true)
            .filter { f == null || Text.norm(it.label).contains(f) }
        return apps.take(80).joinToString(", ") { it.label }.ifEmpty { "Nenhum app encontrado." }
    }
}

// ======================= Música =======================

enum class Player(val id: String, val label: String, val pkg: String) {
    YOUTUBE_MUSIC("youtube_music", "YouTube Music", "com.google.android.apps.youtube.music"),
    SPOTIFY("spotify", "Spotify", "com.spotify.music"),
    YOUTUBE("youtube", "YouTube", "com.google.android.youtube"),
    DEEZER("deezer", "Deezer", "deezer.android.app"),
    AMAZON_MUSIC("amazon_music", "Amazon Music", "com.amazon.mp3"),
    APPLE_MUSIC("apple_music", "Apple Music", "com.apple.android.music"),
    ;

    companion object {
        fun byId(id: String?) = entries.firstOrNull { it.id == id }
        fun installed(ctx: Context) = entries.filter { AppResolver.isInstalled(ctx, it.pkg) }
    }
}

class PlayMusicTool : Tool(
    "play_music",
    "Toca uma música, artista, álbum ou playlist em um player. Se o usuário não disse o player e não há " +
        "preferência salva, NÃO chute: pergunte qual player ele quer (liste os instalados).",
    schema(
        "query" to str("O que tocar, ex.: 'Bohemian Rhapsody Queen'"),
        "player" to str("Player escolhido", Player.entries.map { it.id }),
        required = listOf("query"),
    ),
) {
    override suspend fun run(ctx: ToolContext, args: JsonObject): String {
        val query = args.req("query")
        val installed = Player.installed(ctx.app)
        val player = Player.byId(args.s("player"))
            ?: Player.byId(ctx.memory.get("player_musica"))
            ?: installed.singleOrNull()
            ?: return "PRECISA_PERGUNTAR: qual player usar? Instalados: ${installed.joinToString { it.label }}."

        if (!AppResolver.isInstalled(ctx.app, player.pkg)) {
            return "${player.label} não está instalado. Instalados: ${installed.joinToString { it.label }}."
        }

        val acc = NeroAccessibilityService.instance
        val ok = when (player) {
            // O YouTube Music ignora "tocar da busca" em segundo plano: abrimos a busca e tocamos no 1º resultado.
            Player.YOUTUBE_MUSIC -> launch(
                ctx.app,
                Intent(Intent.ACTION_VIEW, Uri.parse("https://music.youtube.com/search?q=" + Uri.encode(query)))
                    .setPackage(player.pkg),
            )
            Player.YOUTUBE -> launch(ctx.app, Intent(Intent.ACTION_SEARCH).setPackage(player.pkg).putExtra("query", query))
            else -> launch(
                ctx.app,
                Intent(MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH)
                    .setPackage(player.pkg)
                    .putExtra(SearchManager.QUERY, query)
                    .putExtra(MediaStore.EXTRA_MEDIA_FOCUS, "vnd.android.cursor.item/*"),
            ) || (player == Player.SPOTIFY &&
                launch(ctx.app, Intent(Intent.ACTION_VIEW, Uri.parse("spotify:search:" + Uri.encode(query)))))
        }
        if (!ok) return "Não consegui abrir o ${player.label}."

        // Dá o play de verdade (via acessibilidade) quando o app só mostrou a busca.
        if (acc != null) when (player) {
            Player.YOUTUBE_MUSIC -> acc.waitAndClickWhere(9000) { n ->
                val d = n.contentDescription?.toString().orEmpty()
                (d.startsWith("Reproduzir ") || d.startsWith("Play ") || d.startsWith("Tocar ")) &&
                    !d.contains("vídeo", true) && !d.contains("video", true) && !d.startsWith("Tocar tudo")
            }
            Player.YOUTUBE -> { delay(2500); acc.waitAndClick(viewIds = listOf("com.google.android.youtube:id/thumbnail"), timeoutMs = 5000) }
            else -> Unit
        }
        val playing = ensurePlaying(ctx)
        return if (playing) "Tocando \"$query\" no ${player.label}."
        else if (acc == null) "Abri \"$query\" no ${player.label}, mas sem a acessibilidade não consigo apertar play."
        else "Abri \"$query\" no ${player.label}, mas não consegui dar play."
    }

    /** Confere se algo começou a tocar; se não, manda a tecla PLAY para o player ativo. */
    private suspend fun ensurePlaying(ctx: ToolContext): Boolean {
        val am = ctx.app.getSystemService(AudioManager::class.java)
        repeat(12) { if (am.isMusicActive) return true; delay(400) }
        am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PLAY))
        am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MEDIA_PLAY))
        repeat(8) { if (am.isMusicActive) return true; delay(400) }
        return false
    }
}

class MediaControlTool : Tool(
    "media_control",
    "Controla a mídia que está tocando: pausar, continuar, próxima, anterior.",
    schema("action" to str("Ação", listOf("play", "pause", "toggle", "next", "previous", "stop")), required = listOf("action")),
) {
    override suspend fun run(ctx: ToolContext, args: JsonObject): String {
        val code = when (args.req("action")) {
            "play" -> KeyEvent.KEYCODE_MEDIA_PLAY
            "pause" -> KeyEvent.KEYCODE_MEDIA_PAUSE
            "next" -> KeyEvent.KEYCODE_MEDIA_NEXT
            "previous" -> KeyEvent.KEYCODE_MEDIA_PREVIOUS
            "stop" -> KeyEvent.KEYCODE_MEDIA_STOP
            else -> KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
        }
        val am = ctx.app.getSystemService(AudioManager::class.java)
        am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
        am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
        return "Comando de mídia enviado."
    }
}

class VolumeTool : Tool(
    "set_volume",
    "Ajusta o volume de mídia (0 a 100), ou sobe/desce um pouco.",
    schema(
        "percent" to int("Volume desejado de 0 a 100"),
        "direction" to str("Alternativa ao percent", listOf("up", "down", "mute")),
    ),
) {
    override suspend fun run(ctx: ToolContext, args: JsonObject): String {
        val am = ctx.app.getSystemService(AudioManager::class.java)
        val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        val pct = args.i("percent")
        when {
            pct != null -> am.setStreamVolume(AudioManager.STREAM_MUSIC, (pct.coerceIn(0, 100) * max) / 100, AudioManager.FLAG_SHOW_UI)
            args.s("direction") == "mute" -> am.setStreamVolume(AudioManager.STREAM_MUSIC, 0, AudioManager.FLAG_SHOW_UI)
            else -> repeat(2) {
                am.adjustStreamVolume(
                    AudioManager.STREAM_MUSIC,
                    if (args.s("direction") == "down") AudioManager.ADJUST_LOWER else AudioManager.ADJUST_RAISE,
                    AudioManager.FLAG_SHOW_UI,
                )
            }
        }
        val now = am.getStreamVolume(AudioManager.STREAM_MUSIC) * 100 / max
        return "Volume em $now%."
    }
}

// ======================= Sistema / utilidades =======================

class FlashlightTool : Tool(
    "flashlight",
    "Liga ou desliga a lanterna.",
    schema("on" to bool("true para ligar"), required = listOf("on")),
) {
    override suspend fun run(ctx: ToolContext, args: JsonObject): String {
        val cm = ctx.app.getSystemService(CameraManager::class.java)
        val id = cm.cameraIdList.firstOrNull {
            cm.getCameraCharacteristics(it).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
        } ?: return "Este aparelho não tem lanterna."
        val on = args.b("on") ?: true
        cm.setTorchMode(id, on)
        return if (on) "Lanterna ligada." else "Lanterna desligada."
    }
}

class AlarmTool : Tool(
    "set_alarm",
    "Cria um alarme no relógio.",
    schema(
        "hour" to int("Hora 0-23"), "minute" to int("Minuto 0-59"), "label" to str("Descrição opcional"),
        required = listOf("hour", "minute"),
    ),
) {
    override suspend fun run(ctx: ToolContext, args: JsonObject): String {
        val h = args.i("hour") ?: return "Hora inválida."
        val m = args.i("minute") ?: 0
        val ok = launch(
            ctx.app,
            Intent(AlarmClock.ACTION_SET_ALARM)
                .putExtra(AlarmClock.EXTRA_HOUR, h)
                .putExtra(AlarmClock.EXTRA_MINUTES, m)
                .putExtra(AlarmClock.EXTRA_MESSAGE, args.s("label") ?: "Nero")
                .putExtra(AlarmClock.EXTRA_SKIP_UI, true),
        )
        return if (ok) "Alarme criado para %02d:%02d.".format(h, m) else "Não encontrei app de relógio."
    }
}

class TimerTool : Tool(
    "set_timer",
    "Inicia um timer/cronômetro regressivo.",
    schema("seconds" to int("Duração em segundos"), "label" to str("Descrição opcional"), required = listOf("seconds")),
) {
    override suspend fun run(ctx: ToolContext, args: JsonObject): String {
        val s = args.i("seconds") ?: return "Duração inválida."
        val ok = launch(
            ctx.app,
            Intent(AlarmClock.ACTION_SET_TIMER)
                .putExtra(AlarmClock.EXTRA_LENGTH, s)
                .putExtra(AlarmClock.EXTRA_MESSAGE, args.s("label") ?: "Nero")
                .putExtra(AlarmClock.EXTRA_SKIP_UI, true),
        )
        return if (ok) "Timer de $s segundos iniciado." else "Não encontrei app de relógio."
    }
}

class CalendarEventTool : Tool(
    "create_calendar_event",
    "Abre a criação de um evento na agenda já preenchido (o usuário salva na tela da agenda).",
    schema(
        "title" to str("Título"),
        "start" to str("Início em ISO local, ex.: 2026-11-30T14:00"),
        "end" to str("Fim em ISO local (opcional, padrão +1h)"),
        "location" to str("Local opcional"),
        "description" to str("Descrição opcional"),
        required = listOf("title", "start"),
    ),
) {
    override suspend fun run(ctx: ToolContext, args: JsonObject): String {
        val zone = ZoneId.systemDefault()
        val start = runCatching { LocalDateTime.parse(args.req("start")) }.getOrElse { return "Data inválida, use ISO (2026-11-30T14:00)." }
        val end = args.s("end")?.let { runCatching { LocalDateTime.parse(it) }.getOrNull() } ?: start.plusHours(1)
        val ok = launch(
            ctx.app,
            Intent(Intent.ACTION_INSERT, CalendarContract.Events.CONTENT_URI)
                .putExtra(CalendarContract.Events.TITLE, args.req("title"))
                .putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, start.atZone(zone).toInstant().toEpochMilli())
                .putExtra(CalendarContract.EXTRA_EVENT_END_TIME, end.atZone(zone).toInstant().toEpochMilli())
                .putExtra(CalendarContract.Events.EVENT_LOCATION, args.s("location"))
                .putExtra(CalendarContract.Events.DESCRIPTION, args.s("description")),
        )
        return if (ok) "Abri a agenda com o evento preenchido; é só salvar." else "Não encontrei app de agenda."
    }
}

class NavigateTool : Tool(
    "navigate",
    "Abre a navegação GPS (Google Maps/Waze) até um destino.",
    schema(
        "destination" to str("Endereço ou lugar"),
        "mode" to str("Modo", listOf("driving", "walking", "transit", "bicycling")),
        "app" to str("App preferido", listOf("maps", "waze")),
        required = listOf("destination"),
    ),
) {
    override suspend fun run(ctx: ToolContext, args: JsonObject): String {
        val dest = Uri.encode(args.req("destination"))
        if (args.s("app") == "waze" && launch(ctx.app, Intent(Intent.ACTION_VIEW, Uri.parse("https://waze.com/ul?q=$dest&navigate=yes")))) {
            return "Abrindo o Waze."
        }
        val mode = when (args.s("mode")) { "walking" -> "w"; "bicycling" -> "b"; "transit" -> "r"; else -> "d" }
        val ok = launch(ctx.app, Intent(Intent.ACTION_VIEW, Uri.parse("google.navigation:q=$dest&mode=$mode")))
            || launch(ctx.app, Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=$dest")))
        return if (ok) "Navegação iniciada." else "Não encontrei app de mapas."
    }
}

class WebSearchTool : Tool(
    "web_search",
    "Abre uma pesquisa na web no navegador.",
    schema("query" to str("Termo de busca"), required = listOf("query")),
) {
    override suspend fun run(ctx: ToolContext, args: JsonObject): String {
        val q = args.req("query")
        val ok = launch(ctx.app, Intent(Intent.ACTION_WEB_SEARCH).putExtra(SearchManager.QUERY, q))
            || launch(ctx.app, Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com/search?q=" + Uri.encode(q))))
        return if (ok) "Pesquisando \"$q\"." else "Não encontrei navegador."
    }
}

class OpenUrlTool : Tool(
    "open_url",
    "Abre um link/site.",
    schema("url" to str("URL completa"), required = listOf("url")),
) {
    override suspend fun run(ctx: ToolContext, args: JsonObject): String {
        var url = args.req("url")
        if (!url.contains("://")) url = "https://$url"
        return if (launch(ctx.app, Intent(Intent.ACTION_VIEW, Uri.parse(url)))) "Abri $url." else "Não consegui abrir."
    }
}
