package com.nero.assist.tools

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.ContactsContract
import androidx.core.content.ContextCompat
import java.text.Normalizer

object Text {
    fun norm(s: String): String = Normalizer.normalize(s.lowercase().trim(), Normalizer.Form.NFD)
        .replace(Regex("\\p{Mn}+"), "")
        .replace(Regex("[^a-z0-9 ]"), " ")
        .replace(Regex("\\s+"), " ").trim()

    fun levenshtein(a: String, b: String): Int {
        val dp = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            var prev = dp[0]; dp[0] = i
            for (j in 1..b.length) {
                val tmp = dp[j]
                dp[j] = minOf(dp[j] + 1, dp[j - 1] + 1, prev + if (a[i - 1] == b[j - 1]) 0 else 1)
                prev = tmp
            }
        }
        return dp[b.length]
    }

    /** 0..1, quanto maior mais parecido. */
    fun score(query: String, candidate: String): Double {
        val q = norm(query); val c = norm(candidate)
        if (q.isEmpty() || c.isEmpty()) return 0.0
        if (q == c) return 1.0
        if (c.startsWith(q) || c.split(" ").contains(q)) return 0.92
        if (c.contains(q) || q.contains(c)) return 0.8
        val qt = q.split(" ").toSet(); val ct = c.split(" ").toSet()
        val overlap = qt.intersect(ct).size.toDouble() / qt.size
        val lev = 1.0 - levenshtein(q, c).toDouble() / maxOf(q.length, c.length)
        return maxOf(overlap * 0.85, lev * 0.9)
    }
}

data class AppInfo(val label: String, val pkg: String)

object AppResolver {
    @Volatile private var cache: List<AppInfo>? = null

    fun apps(ctx: Context, refresh: Boolean = false): List<AppInfo> {
        cache?.takeIf { !refresh }?.let { return it }
        val pm = ctx.packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val list = pm.queryIntentActivities(intent, 0)
            .map { AppInfo(it.loadLabel(pm).toString(), it.activityInfo.packageName) }
            .distinctBy { it.pkg }
            .sortedBy { it.label.lowercase() }
        cache = list
        return list
    }

    fun find(ctx: Context, name: String): Pair<AppInfo?, List<AppInfo>> {
        val ranked = apps(ctx).map { it to Text.score(name, it.label) }.sortedByDescending { it.second }
        val best = ranked.firstOrNull()?.takeIf { it.second >= 0.72 }?.first
        return best to ranked.take(4).map { it.first }
    }

    fun isInstalled(ctx: Context, pkg: String): Boolean =
        runCatching { ctx.packageManager.getPackageInfo(pkg, 0); true }.getOrDefault(false)
}

data class Contact(val name: String, val number: String)

object ContactResolver {
    fun hasPermission(ctx: Context) =
        ContextCompat.checkSelfPermission(ctx, Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED

    fun looksLikeNumber(s: String) = s.count { it.isDigit() } >= 8 && s.all { it.isDigit() || it in "+-() " }

    /** Devolve candidatos ordenados por semelhança. */
    fun search(ctx: Context, query: String): List<Contact> {
        if (looksLikeNumber(query)) return listOf(Contact(query, query))
        if (!hasPermission(ctx)) return emptyList()
        val out = mutableListOf<Pair<Contact, Double>>()
        ctx.contentResolver.query(
            ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
            arrayOf(
                ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                ContactsContract.CommonDataKinds.Phone.NUMBER,
            ),
            null, null, null,
        )?.use { c ->
            while (c.moveToNext()) {
                val name = c.getString(0) ?: continue
                val num = c.getString(1) ?: continue
                val sc = Text.score(query, name)
                if (sc >= 0.6) out += Contact(name, num) to sc
            }
        }
        return out.sortedByDescending { it.second }
            .map { it.first }
            .distinctBy { it.name.lowercase() to digits(it.number).takeLast(8) }
    }

    fun digits(s: String) = s.filter { it.isDigit() }

    /** Formato internacional sem "+" (ex.: 5511999998888), assumindo Brasil quando faltar DDI. */
    fun international(number: String): String {
        var d = digits(number)
        if (d.startsWith("00")) d = d.drop(2)
        if (d.startsWith("0") && d.length in 11..12) d = d.drop(1) // 0 + DDD + número
        if (d.length in 10..11) d = "55$d"
        return d
    }

    sealed class Result {
        data class Found(val contact: Contact) : Result()
        data class Ambiguous(val options: List<Contact>) : Result()
        data class NotFound(val reason: String) : Result()
    }

    fun resolve(ctx: Context, query: String): Result {
        if (looksLikeNumber(query)) return Result.Found(Contact(query, query))
        if (!hasPermission(ctx)) return Result.NotFound("Sem permissão de contatos. Peça ao usuário para liberar no app do Nero.")
        val found = search(ctx, query)
        return when {
            found.isEmpty() -> Result.NotFound("Nenhum contato parecido com \"$query\".")
            found.size == 1 -> Result.Found(found[0])
            Text.norm(found[0].name) == Text.norm(query) && Text.norm(found[1].name) != Text.norm(query) -> Result.Found(found[0])
            else -> Result.Ambiguous(found.take(4))
        }
    }

    fun describeAmbiguity(r: Result.Ambiguous) =
        "Vários contatos possíveis: " + r.options.joinToString("; ") { it.name } +
            ". Pergunte ao usuário qual deles e chame a ferramenta de novo com o nome completo."
}
