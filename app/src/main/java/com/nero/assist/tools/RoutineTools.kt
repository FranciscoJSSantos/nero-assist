package com.nero.assist.tools

import android.Manifest
import android.annotation.SuppressLint
import android.content.pm.PackageManager
import android.location.LocationManager
import android.provider.CalendarContract
import com.nero.assist.data.MemoryKind
import com.nero.assist.data.MemoryStore
import com.nero.assist.llm.Http
import com.nero.assist.service.NeroPower
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.net.URLEncoder
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.math.roundToInt

/** Separador dos passos de uma rotina dentro do valor guardado na memória. */
private const val SEP = " → "

class SaveRoutineTool : Tool(
    "save_routine",
    "Cria ou substitui uma rotina: um nome-gatilho (ex.: 'bom dia', 'chegando em casa') e passos em ordem, " +
        "cada um um pedido curto que você mesmo saberia executar (ex.: 'dizer o clima', 'ler a agenda de hoje', " +
        "'tocar lo-fi no YouTube Music'). Use quando o usuário pedir para criar/alterar uma rotina.",
    schema(
        "name" to str("Nome da rotina / frase que a dispara, ex.: bom dia"),
        "steps" to arr("Passos em ordem, cada um um pedido curto"),
        required = listOf("name", "steps"),
    ),
) {
    override suspend fun run(ctx: ToolContext, args: JsonObject): String {
        val name = args.req("name")
        val steps = (args["steps"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim() }
            ?.filter { it.isNotEmpty() }.orEmpty()
        if (steps.isEmpty()) return "PRECISA_PERGUNTAR: quais passos a rotina \"$name\" deve ter?"
        ctx.memory.put(MemoryKind.ROUTINE, name, steps.joinToString(SEP), "user")
        return "Rotina \"$name\" salva com ${steps.size} passos: ${steps.joinToString("; ")}."
    }
}

class RunRoutineTool : Tool(
    "run_routine",
    "Busca os passos de uma rotina salva. Chame quando o usuário disser o nome de uma rotina (ex.: 'bom dia'); " +
        "depois execute cada passo em ordem com as outras ferramentas.",
    schema("name" to str("Nome da rotina"), required = listOf("name")),
) {
    override suspend fun run(ctx: ToolContext, args: JsonObject): String {
        val name = args.req("name")
        val routines = ctx.memory.items.value.filter { it.kind == MemoryKind.ROUTINE }
        val hit = routines.firstOrNull { it.key == MemoryStore.normKey(name) }
            ?: routines.maxByOrNull { Text.score(name, it.key.replace('_', ' ')) }
                ?.takeIf { Text.score(name, it.key.replace('_', ' ')) >= 0.75 }
            ?: return "Rotina \"$name\" não existe. Rotinas salvas: ${routines.joinToString { it.key.replace('_', ' ') }.ifEmpty { "nenhuma" }}."
        val steps = hit.value.split(SEP).map { it.trim() }.filter { it.isNotEmpty() }
        return "Rotina \"${hit.key.replace('_', ' ')}\". Execute AGORA, em ordem, sem pedir confirmação extra " +
            "(as ações sensíveis continuam sendo confirmadas pelo sistema):\n" +
            steps.mapIndexed { i, s -> "${i + 1}. $s" }.joinToString("\n") +
            "\nNo fim, responda com UM resumo falado curto juntando as informações (clima, agenda…)."
    }
}

class WeatherTool : Tool(
    "get_weather",
    "Clima de hoje: agora, mínima/máxima e chance de chuva. Sem cidade, usa a memória (cidade) ou a localização aproximada.",
    schema("city" to str("Opcional: cidade")),
) {
    private val json = Json { ignoreUnknownKeys = true }

    @SuppressLint("MissingPermission")
    private fun lastLocation(ctx: ToolContext): Pair<Double, Double>? {
        if (ctx.app.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) != PackageManager.PERMISSION_GRANTED) return null
        val lm = ctx.app.getSystemService(LocationManager::class.java) ?: return null
        return lm.getProviders(true).mapNotNull { runCatching { lm.getLastKnownLocation(it) }.getOrNull() }
            .maxByOrNull { it.time }?.let { it.latitude to it.longitude }
    }

    private fun describe(code: Int) = when (code) {
        0 -> "céu limpo"; 1 -> "quase sem nuvens"; 2 -> "parcialmente nublado"; 3 -> "nublado"
        45, 48 -> "neblina"; in 51..57 -> "garoa"; in 61..67 -> "chuva"; in 71..77 -> "neve"
        in 80..82 -> "pancadas de chuva"; in 95..99 -> "tempestade"; else -> "tempo instável"
    }

    override suspend fun run(ctx: ToolContext, args: JsonObject): String = withContext(Dispatchers.IO) {
        val city = args.s("city") ?: ctx.memory.get("cidade")
        val (lat, lon, place) = if (city != null) {
            val url = "https://geocoding-api.open-meteo.com/v1/search?count=1&language=pt&name=" +
                URLEncoder.encode(city, "UTF-8")
            val r = json.parseToJsonElement(Http.get(url)).jsonObject["results"]?.jsonArray?.firstOrNull()?.jsonObject
                ?: return@withContext "Não achei a cidade \"$city\"."
            Triple(r["latitude"]!!.jsonPrimitive.doubleOrNull!!, r["longitude"]!!.jsonPrimitive.doubleOrNull!!,
                r["name"]?.jsonPrimitive?.contentOrNull ?: city)
        } else {
            val loc = lastLocation(ctx)
                ?: return@withContext "PRECISA_PERGUNTAR: de qual cidade você quer o clima? (posso guardar com remember fact cidade)"
            Triple(loc.first, loc.second, "sua região")
        }
        // Coordenadas arredondadas (~1 km): suficiente para o clima, sem mandar a posição exata.
        val la = "%.2f".format(java.util.Locale.US, lat); val lo = "%.2f".format(java.util.Locale.US, lon)
        val url = "https://api.open-meteo.com/v1/forecast?latitude=$la&longitude=$lo&timezone=auto&forecast_days=1" +
            "&current=temperature_2m,weather_code&daily=temperature_2m_max,temperature_2m_min,precipitation_probability_max"
        val root = json.parseToJsonElement(Http.get(url)).jsonObject
        val cur = root["current"]!!.jsonObject
        val daily = root["daily"]!!.jsonObject
        fun d(k: String) = daily[k]?.jsonArray?.firstOrNull()?.jsonPrimitive?.doubleOrNull
        val now = cur["temperature_2m"]?.jsonPrimitive?.doubleOrNull?.roundToInt()
        val code = cur["weather_code"]?.jsonPrimitive?.doubleOrNull?.toInt() ?: -1
        "Clima em $place: ${now}°C agora, ${describe(code)}; mínima ${d("temperature_2m_min")?.roundToInt()}°, " +
            "máxima ${d("temperature_2m_max")?.roundToInt()}°, chance de chuva ${d("precipitation_probability_max")?.roundToInt() ?: 0}%."
    }
}

class CalendarDayTool : Tool(
    "read_calendar",
    "Lista os compromissos da agenda de hoje ou de amanhã.",
    schema("day" to str("Qual dia", listOf("today", "tomorrow"))),
) {
    override suspend fun run(ctx: ToolContext, args: JsonObject): String = withContext(Dispatchers.IO) {
        if (ctx.app.checkSelfPermission(Manifest.permission.READ_CALENDAR) != PackageManager.PERMISSION_GRANTED)
            return@withContext "Sem permissão de agenda. Peça para liberar em Nero › Ajustes › Permissões."
        val zone = ZoneId.systemDefault()
        val day = if (args.s("day") == "tomorrow") LocalDate.now().plusDays(1) else LocalDate.now()
        val start = day.atStartOfDay(zone).toInstant().toEpochMilli()
        val end = day.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
        val uri = CalendarContract.Instances.CONTENT_URI.buildUpon()
            .appendPath(start.toString()).appendPath(end.toString()).build()
        val cols = arrayOf(CalendarContract.Instances.TITLE, CalendarContract.Instances.BEGIN, CalendarContract.Instances.ALL_DAY)
        val fmt = DateTimeFormatter.ofPattern("HH:mm")
        val events = mutableListOf<String>()
        ctx.app.contentResolver.query(uri, cols, null, null, "${CalendarContract.Instances.BEGIN} ASC")?.use { c ->
            while (c.moveToNext() && events.size < 15) {
                val title = c.getString(0)?.takeIf { it.isNotBlank() } ?: "(sem título)"
                val time = if (c.getInt(2) == 1) "dia todo"
                else java.time.Instant.ofEpochMilli(c.getLong(1)).atZone(zone).format(fmt)
                events += "$time $title"
            }
        }
        val label = if (args.s("day") == "tomorrow") "amanhã" else "hoje"
        if (events.isEmpty()) "Nada na agenda $label." else "Agenda de $label: ${events.joinToString("; ")}."
    }
}

class SetListeningTool : Tool(
    "set_listening",
    "Põe o Nero para dormir (para de escutar a palavra de ativação e libera o microfone) ou acorda. " +
        "Use para 'vai dormir', 'para de ouvir', 'acorda'.",
    schema("on" to bool("true = acordado (escutando), false = dormindo"), required = listOf("on")),
) {
    override suspend fun run(ctx: ToolContext, args: JsonObject): String {
        val on = args.b("on") ?: return "PRECISA_PERGUNTAR: quer que eu durma ou fique acordado?"
        val err = withContext(Dispatchers.Main) { NeroPower.setAwake(ctx.app, on) }
        return err ?: if (on) "Acordado: escutando de novo." else
            "Dormindo. Para me acordar: botão no app, bloco nas configurações rápidas ou segurar o power."
    }
}
