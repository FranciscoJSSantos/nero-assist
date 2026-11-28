package com.nero.assist.ui

import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.*
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nero.assist.NeroApp
import com.nero.assist.R
import com.nero.assist.agent.Phase
import com.nero.assist.agent.UiState
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private val Navy = Color(0xFF1E2A5A)
private val Crimson = Color(0xFFB8434F)
private val Sky = Color(0xFF8FB4FF)

/** Tela cheia de conversa: o mascote "fala" com você. Aberta pelo wake word "Nero" / "Ok Nero". */
class ConversationActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContent {
            MaterialTheme(colorScheme = darkColorScheme(primary = Sky)) {
                val ui by NeroApp.controller.state.collectAsState()
                ConversationScreen(ui, onClose = { NeroApp.controller.cancel(); finish() })
                // Fecha sozinha alguns segundos depois que a conversa acaba.
                LaunchedEffect(ui.phase) {
                    if (ui.phase == Phase.IDLE) {
                        delay(7000)
                        if (!NeroApp.controller.busy) finish()
                    }
                }
            }
        }
    }

    override fun onStart() { super.onStart(); NeroApp.controller.setConversationVisible(true) }
    override fun onStop() { NeroApp.controller.setConversationVisible(false); super.onStop() }
}

@Composable
private fun ConversationScreen(ui: UiState, onClose: () -> Unit) {
    Box(
        Modifier.fillMaxSize().background(
            Brush.verticalGradient(listOf(Color(0xFF101A3C), Color(0xFF070A16))),
        ),
    ) {
        // Fechar
        IconButton(onClick = onClose, modifier = Modifier.align(Alignment.TopEnd).padding(top = 36.dp, end = 12.dp)) {
            Icon(Icons.Filled.Close, "Fechar", tint = Color(0xFF8A93B5))
        }

        Column(
            Modifier.fillMaxSize().padding(horizontal = 24.dp).padding(top = 72.dp, bottom = 32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            // Histórico recente (esmaecido)
            Column(Modifier.fillMaxWidth().weight(1f), verticalArrangement = Arrangement.Bottom) {
                val history = ui.lines.dropLast(1).takeLast(4)
                history.forEachIndexed { i, l ->
                    val a = 0.25f + 0.15f * i
                    Text(
                        l.text, color = if (l.fromUser) Sky else Color.White,
                        fontSize = 14.sp, modifier = Modifier.fillMaxWidth().alpha(a).padding(vertical = 3.dp),
                        textAlign = if (l.fromUser) TextAlign.End else TextAlign.Start, maxLines = 2,
                    )
                }
            }

            Mascot(ui, Modifier.size(270.dp))

            Spacer(Modifier.height(10.dp))
            StatusChip(ui.phase, ui.status)
            Spacer(Modifier.height(18.dp))

            // Texto principal: o que você está falando ou o que o Nero respondeu
            val (mainText, fromUser) = when {
                ui.phase == Phase.CONFIRMING -> (ui.confirmPrompt ?: "") to false
                ui.partial.isNotBlank() -> ui.partial to true
                else -> (ui.lines.lastOrNull()?.text ?: "Fala aí. Tô ouvindo.") to (ui.lines.lastOrNull()?.fromUser == true)
            }
            AnimatedContent(mainText, transitionSpec = { fadeIn(tween(200)) togetherWith fadeOut(tween(150)) }, label = "txt") { t ->
                Text(
                    t, color = if (fromUser) Sky else Color.White,
                    fontSize = if (fromUser) 20.sp else 23.sp,
                    fontStyle = if (fromUser) FontStyle.Italic else FontStyle.Normal,
                    fontWeight = if (fromUser) FontWeight.Normal else FontWeight.Medium,
                    textAlign = TextAlign.Center, lineHeight = 30.sp,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 90.dp),
                )
            }

            Spacer(Modifier.height(16.dp))
            BottomControls(ui)
        }
    }
}

@Composable
private fun Mascot(ui: UiState, modifier: Modifier) {
    val inf = rememberInfiniteTransition(label = "m")
    // respiração (sempre)
    val breathe by inf.animateFloat(1f, 1.035f, infiniteRepeatable(tween(1800, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "b")
    // balanço ao pensar
    val wobble by inf.animateFloat(-5f, 5f, infiniteRepeatable(tween(520, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "w")
    val bob by inf.animateFloat(0f, -10f, infiniteRepeatable(tween(520, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "y")
    // anéis ao ouvir
    val ring by inf.animateFloat(0f, 1f, infiniteRepeatable(tween(1400, easing = LinearEasing)), label = "r")

    // "fala": pulinho a cada palavra do TTS
    val talk = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(ui.wordTick) {
        if (ui.phase == Phase.SPEAKING || ui.phase == Phase.CONFIRMING) scope.launch {
            talk.snapTo(1f); talk.animateTo(0f, tween(260, easing = FastOutSlowInEasing))
        }
    }
    val level by animateFloatAsState(ui.level, tween(120), label = "lvl")

    val thinking = ui.phase == Phase.THINKING
    val listening = ui.phase == Phase.LISTENING

    Box(modifier, contentAlignment = Alignment.Center) {
        // brilho de fundo
        Canvas(Modifier.fillMaxSize()) {
            val r = size.minDimension / 2
            drawCircle(
                Brush.radialGradient(
                    listOf((if (listening) Sky else Navy).copy(alpha = 0.55f), Color.Transparent),
                    radius = r * (1.05f + level * 0.25f),
                ),
                radius = r * (1.05f + level * 0.25f),
            )
            if (listening) {
                for (k in 0..1) {
                    val p = (ring + k * 0.5f) % 1f
                    drawCircle(
                        Sky.copy(alpha = (1f - p) * 0.5f), radius = r * (0.7f + p * 0.45f),
                        style = Stroke(width = 4f),
                    )
                }
            }
            if (ui.phase == Phase.CONFIRMING) {
                drawCircle(Crimson.copy(alpha = 0.35f), radius = r * 0.95f, style = Stroke(width = 6f))
            }
        }
        Image(
            painterResource(R.drawable.nero_mascot), "Nero",
            Modifier.fillMaxSize(0.82f).graphicsLayer {
                val s = breathe + level * 0.06f
                scaleX = s * (1f - talk.value * 0.04f)
                scaleY = s * (1f + talk.value * 0.07f)
                rotationZ = if (thinking) wobble else if (ui.phase == Phase.CONFIRMING) -6f else 0f
                translationY = if (thinking) bob else -talk.value * 14f
                transformOrigin = androidx.compose.ui.graphics.TransformOrigin(0.5f, 1f)
            },
        )
    }
}

@Composable
private fun StatusChip(phase: Phase, status: String) {
    val (label, color) = when (phase) {
        Phase.LISTENING -> "Ouvindo" to Sky
        Phase.THINKING -> status.ifBlank { "Pensando…" } to Color(0xFFFFC46B)
        Phase.SPEAKING -> "Falando" to Color.White
        Phase.CONFIRMING -> "Confirma?" to Crimson
        Phase.IDLE -> "Nero" to Color(0xFF8A93B5)
    }
    Row(
        Modifier.background(color.copy(alpha = 0.12f), RoundedCornerShape(50)).padding(horizontal = 14.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(8.dp).background(color, CircleShape))
        Spacer(Modifier.width(8.dp))
        Text(label, color = color, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun BottomControls(ui: UiState) {
    if (ui.phase == Phase.CONFIRMING) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Button(
                onClick = { NeroApp.controller.answerConfirmation(false) },
                modifier = Modifier.weight(1f).height(56.dp),
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF2A3150)),
            ) { Text("Não", fontSize = 18.sp, color = Color.White) }
            Button(
                onClick = { NeroApp.controller.answerConfirmation(true) },
                modifier = Modifier.weight(1f).height(56.dp),
                colors = ButtonDefaults.buttonColors(containerColor = Crimson),
            ) { Text("Sim", fontSize = 18.sp, color = Color.White) }
        }
    } else {
        val idle = ui.phase == Phase.IDLE
        FilledIconButton(
            onClick = { if (idle) NeroApp.controller.startVoiceSession() else NeroApp.controller.cancel() },
            modifier = Modifier.size(68.dp),
            colors = IconButtonDefaults.filledIconButtonColors(containerColor = if (idle) Navy else Crimson),
        ) {
            Icon(if (idle) Icons.Filled.Mic else Icons.Filled.Close, if (idle) "Falar" else "Parar", tint = Color.White, modifier = Modifier.size(30.dp))
        }
    }
}
