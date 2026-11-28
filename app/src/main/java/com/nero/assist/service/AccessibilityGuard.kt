package com.nero.assist.service

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.provider.Settings
import android.util.Log

/**
 * A Xiaomi/HyperOS desliga a acessibilidade de um app quando ele é atualizado ou forçado a parar.
 * Se o usuário concedeu WRITE_SECURE_SETTINGS (uma vez, via adb), o Nero religa a própria acessibilidade.
 *
 *   adb shell pm grant com.nero.assist android.permission.WRITE_SECURE_SETTINGS
 */
object AccessibilityGuard {

    fun canSelfEnable(ctx: Context) =
        ctx.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED

    /** Religa o serviço de acessibilidade do Nero, preservando os de outros apps. Retorna true se ficou ativo. */
    fun ensureEnabled(ctx: Context): Boolean {
        ensureNotificationAccess(ctx)
        val me = ComponentName(ctx, NeroAccessibilityService::class.java).flattenToString()
        val cr = ctx.contentResolver
        val current = Settings.Secure.getString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES).orEmpty()
        val list = current.split(':').filter { it.isNotBlank() }
        // Já está na lista: não reescreve (reescrever força o sistema a religar todos os serviços).
        if (list.any { it.equals(me, ignoreCase = true) }) return true
        if (!canSelfEnable(ctx)) return false
        return try {
            val updated = (list.filterNot { it.equals(me, ignoreCase = true) } + me).joinToString(":")
            Settings.Secure.putString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, updated)
            Settings.Secure.putString(cr, Settings.Secure.ACCESSIBILITY_ENABLED, "1")
            Log.i("Nero", "acessibilidade religada automaticamente")
            true
        } catch (e: Exception) {
            Log.w("Nero", "não consegui religar acessibilidade", e)
            false
        }
    }

    /**
     * Religa o acesso a notificações SÓ se o usuário já o concedeu antes (o OEM pode revogar em updates).
     * Nunca concede por conta própria.
     */
    private fun ensureNotificationAccess(ctx: Context) {
        if (!NeroNotificationListener.everEnabled(ctx) || !canSelfEnable(ctx)) return
        if (NeroNotificationListener.isEnabled(ctx)) return
        runCatching {
            val key = "enabled_notification_listeners"
            val cr = ctx.contentResolver
            val list = Settings.Secure.getString(cr, key).orEmpty().split(':').filter { it.isNotBlank() }
            val me = NeroNotificationListener.component(ctx).flattenToString()
            Settings.Secure.putString(cr, key, (list + me).joinToString(":"))
            Log.i("Nero", "acesso a notificações religado")
        }.onFailure { Log.w("Nero", "não consegui religar notificações", it) }
    }
}
