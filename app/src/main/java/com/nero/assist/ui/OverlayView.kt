package com.nero.assist.ui

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import com.nero.assist.agent.AssistantController
import com.nero.assist.agent.Phase
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Cartão flutuante na parte de baixo da tela, por cima de qualquer app (permissão "sobrepor apps").
 * Não rouba o foco: o app que o Nero abriu continua utilizável e legível pela acessibilidade.
 */
class OverlayView(private val context: Context, private val controller: AssistantController) {

    private val wm = context.getSystemService(WindowManager::class.java)
    private var root: View? = null
    private var collectJob: Job? = null
    private val scope = CoroutineScope(Dispatchers.Main)

    private lateinit var status: TextView
    private lateinit var body: TextView
    private lateinit var buttons: LinearLayout

    fun canShow() = Settings.canDrawOverlays(context)

    fun show() {
        if (root != null || !canShow()) return
        val dp = context.resources.displayMetrics.density
        fun px(v: Int) = (v * dp).toInt()

        status = TextView(context).apply {
            setTextColor(Color.parseColor("#B9A8FF")); textSize = 13f; typeface = Typeface.DEFAULT_BOLD
        }
        body = TextView(context).apply {
            setTextColor(Color.WHITE); textSize = 17f; maxLines = 5
            setPadding(0, px(6), 0, 0)
        }
        fun btn(label: String, bg: String, onClick: () -> Unit) = Button(context).apply {
            text = label; setTextColor(Color.WHITE); isAllCaps = false; textSize = 15f
            background = GradientDrawable().apply { cornerRadius = px(22).toFloat(); setColor(Color.parseColor(bg)) }
            setOnClickListener { onClick() }
            layoutParams = LinearLayout.LayoutParams(0, px(44), 1f).apply { marginEnd = px(8) }
        }
        buttons = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, px(12), 0, 0)
            addView(btn("Sim", "#7C5CFF") { controller.answerConfirmation(true) })
            addView(btn("Não", "#3A3A4A") { controller.answerConfirmation(false) })
            visibility = View.GONE
        }
        val close = TextView(context).apply {
            text = "✕"; setTextColor(Color.parseColor("#9090A0")); textSize = 18f
            setPadding(px(12), 0, 0, px(8))
            setOnClickListener { controller.cancel(); hide() }
        }
        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(status, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            addView(close)
        }
        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(18), px(14), px(18), px(16))
            background = GradientDrawable().apply {
                cornerRadius = px(24).toFloat()
                setColor(Color.parseColor("#F01A1A26"))
                setStroke(px(1), Color.parseColor("#557C5CFF"))
            }
            elevation = px(8).toFloat()
            addView(header); addView(body); addView(buttons)
        }
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.BOTTOM
            x = 0; y = px(24)
            horizontalMargin = 0.03f
        }
        runCatching { wm.addView(card, lp) }.onSuccess {
            root = card
            collectJob = scope.launch { controller.state.collect { render(it) } }
        }
    }

    private fun render(s: com.nero.assist.agent.UiState) {
        status.text = when (s.phase) {
            Phase.LISTENING -> "● Ouvindo"
            Phase.THINKING -> s.status.ifBlank { "Pensando…" }
            Phase.SPEAKING -> "Nero"
            Phase.CONFIRMING -> "Confirma?"
            Phase.IDLE -> "Nero"
        }
        body.text = when {
            s.phase == Phase.CONFIRMING -> s.confirmPrompt ?: ""
            s.partial.isNotBlank() -> s.partial
            else -> s.lines.lastOrNull()?.text ?: "Pode falar…"
        }
        buttons.visibility = if (s.phase == Phase.CONFIRMING) View.VISIBLE else View.GONE
    }

    fun hide() {
        collectJob?.cancel(); collectJob = null
        root?.let { runCatching { wm.removeView(it) } }
        root = null
    }
}
