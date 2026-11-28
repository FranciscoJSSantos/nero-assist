package com.nero.assist.tools

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.telephony.SmsManager
import androidx.core.content.ContextCompat
import com.nero.assist.service.NeroAccessibilityService
import kotlinx.serialization.json.JsonObject

/** Resolve o contato e devolve (contato, mensagem de erro para o LLM). */
private fun resolveOrExplain(ctx: ToolContext, query: String): Pair<Contact?, String?> =
    when (val r = ContactResolver.resolve(ctx.app, query)) {
        is ContactResolver.Result.Found -> r.contact to null
        is ContactResolver.Result.Ambiguous -> null to ContactResolver.describeAmbiguity(r)
        is ContactResolver.Result.NotFound -> null to r.reason
    }

class CallTool : Tool(
    "call",
    "Liga para um contato ou número.",
    schema("contact" to str("Nome do contato ou número"), required = listOf("contact")),
) {
    override fun confirmation(ctx: ToolContext, args: JsonObject): String? {
        val (c, _) = resolveOrExplain(ctx, args.req("contact"))
        return c?.let { "Ligar para ${it.name}?" }
    }

    override suspend fun run(ctx: ToolContext, args: JsonObject): String {
        val (c, err) = resolveOrExplain(ctx, args.req("contact"))
        c ?: return err!!
        val uri = Uri.parse("tel:" + Uri.encode(c.number))
        val canCall = ContextCompat.checkSelfPermission(ctx.app, Manifest.permission.CALL_PHONE) == PackageManager.PERMISSION_GRANTED
        val ok = if (canCall) launch(ctx.app, Intent(Intent.ACTION_CALL, uri)) else launch(ctx.app, Intent(Intent.ACTION_DIAL, uri))
        return when {
            !ok -> "Não consegui iniciar a ligação."
            canCall -> "Ligando para ${c.name}."
            else -> "Abri o discador com o número de ${c.name} (sem permissão de ligação direta)."
        }
    }
}

class SendSmsTool : Tool(
    "send_sms",
    "Envia um SMS para um contato ou número.",
    schema("contact" to str("Nome do contato ou número"), "message" to str("Texto da mensagem"), required = listOf("contact", "message")),
) {
    override fun confirmation(ctx: ToolContext, args: JsonObject): String? {
        val (c, _) = resolveOrExplain(ctx, args.req("contact"))
        return c?.let { "Enviar SMS para ${it.name} dizendo: \"${args.req("message")}\"?" }
    }

    override suspend fun run(ctx: ToolContext, args: JsonObject): String {
        val (c, err) = resolveOrExplain(ctx, args.req("contact"))
        c ?: return err!!
        val msg = args.req("message")
        val canSend = ContextCompat.checkSelfPermission(ctx.app, Manifest.permission.SEND_SMS) == PackageManager.PERMISSION_GRANTED
        if (!canSend) {
            val ok = launch(ctx.app, Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:" + c.number)).putExtra("sms_body", msg))
            return if (ok) "Abri o app de mensagens com o texto pronto (falta permissão de SMS)." else "Não consegui abrir o SMS."
        }
        val sms = if (Build.VERSION.SDK_INT >= 31) ctx.app.getSystemService(SmsManager::class.java)
        else @Suppress("DEPRECATION") SmsManager.getDefault()
        sms.sendMultipartTextMessage(c.number, null, sms.divideMessage(msg), null, null)
        return "SMS enviado para ${c.name}."
    }
}

class WhatsAppTool : Tool(
    "send_whatsapp",
    "Envia uma mensagem de WhatsApp para um contato ou número.",
    schema(
        "contact" to str("Nome do contato ou número"),
        "message" to str("Texto da mensagem"),
        "business" to bool("true para usar o WhatsApp Business"),
        required = listOf("contact", "message"),
    ),
) {
    override fun confirmation(ctx: ToolContext, args: JsonObject): String? {
        val (c, _) = resolveOrExplain(ctx, args.req("contact"))
        return c?.let { "Mandar no WhatsApp para ${it.name}: \"${args.req("message")}\"?" }
    }

    override suspend fun run(ctx: ToolContext, args: JsonObject): String {
        val (c, err) = resolveOrExplain(ctx, args.req("contact"))
        c ?: return err!!
        val pkgs = listOf("com.whatsapp", "com.whatsapp.w4b").let { if (args.b("business") == true) it.reversed() else it }
        val pkg = pkgs.firstOrNull { AppResolver.isInstalled(ctx.app, it) } ?: return "WhatsApp não está instalado."
        val phone = ContactResolver.international(c.number)
        val uri = Uri.parse("https://api.whatsapp.com/send?phone=$phone&text=" + Uri.encode(args.req("message")))
        if (!launch(ctx.app, Intent(Intent.ACTION_VIEW, uri).setPackage(pkg))) return "Não consegui abrir o WhatsApp."

        val acc = NeroAccessibilityService.instance
            ?: return "Abri a conversa com ${c.name} com o texto pronto. Ative a acessibilidade do Nero para eu apertar enviar sozinho."
        val sent = acc.waitAndClick(viewIds = listOf("$pkg:id/send"), labels = listOf("Enviar", "Send"), timeoutMs = 8000)
        return if (sent) "Mensagem enviada para ${c.name} no WhatsApp."
        else "Abri a conversa com ${c.name}, mas não achei o botão enviar. Talvez o número não tenha WhatsApp."
    }
}

class ShareTextTool : Tool(
    "share_text",
    "Abre o menu de compartilhar do Android com um texto (para enviar por qualquer app).",
    schema("text" to str("Texto a compartilhar"), required = listOf("text")),
) {
    override suspend fun run(ctx: ToolContext, args: JsonObject): String {
        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, args.req("text"))
        return if (launch(ctx.app, Intent.createChooser(send, "Compartilhar"))) "Abri o compartilhamento." else "Falhou."
    }
}
