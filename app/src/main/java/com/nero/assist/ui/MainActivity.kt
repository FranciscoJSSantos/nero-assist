package com.nero.assist.ui

import android.Manifest
import android.annotation.SuppressLint
import android.app.role.RoleManager
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.widget.Toast
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.*
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.nero.assist.NeroApp
import com.nero.assist.R
import com.nero.assist.agent.Line
import com.nero.assist.agent.Phase
import com.nero.assist.data.Provider
import com.nero.assist.llm.ChatMsg
import com.nero.assist.llm.LlmClient
import com.nero.assist.service.AccessibilityGuard
import com.nero.assist.service.NeroNotificationListener
import com.nero.assist.service.NeroPower
import com.nero.assist.service.NeroAccessibilityService
import com.nero.assist.service.WakeWordService
import com.nero.assist.voice.VoskEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// Paleta tirada do mascote
private val Bg = Color(0xFF0B1020)
private val Surface1 = Color(0xFF141B33)
private val Surface2 = Color(0xFF1C2545)
private val Navy = Color(0xFF2A3A7A)
private val Sky = Color(0xFF8FB4FF)
private val Crimson = Color(0xFFD0505C)
private val Ok = Color(0xFF5EE0A0)
private val Muted = Color(0xFF8A93B5)

private enum class Tab(val label: String, val icon: ImageVector) {
    HOME("Início", Icons.Filled.Home),
    MEMORY("Memória", Icons.Filled.Psychology),
    SETTINGS("Ajustes", Icons.Filled.Tune),
}

class MainActivity : ComponentActivity() {

    companion object { const val EXTRA_LISTEN = "listen" }

    private var tick by mutableIntStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(
                colorScheme = darkColorScheme(
                    primary = Sky, onPrimary = Bg, secondary = Crimson,
                    background = Bg, surface = Surface1, surfaceVariant = Surface2,
                ),
            ) {
                Surface(Modifier.fillMaxSize(), color = Bg) { App(tick) }
            }
        }
        if (intent?.getBooleanExtra(EXTRA_LISTEN, false) == true) NeroApp.controller.startVoiceSession()
    }

    override fun onPause() {
        NeroApp.controller.setMainVisible(false)
        super.onPause()
    }

    override fun onResume() {
        super.onResume()
        NeroApp.controller.setMainVisible(true)
        AccessibilityGuard.ensureEnabled(this)
        tick++
        if (NeroApp.settings.wakeWordEnabled && !WakeWordService.running.value && has(Manifest.permission.RECORD_AUDIO)) {
            WakeWordService.start(this)
        }
    }

    private fun has(p: String) = ContextCompat.checkSelfPermission(this, p) == PackageManager.PERMISSION_GRANTED

    private fun isDefaultAssistant(): Boolean =
        if (Build.VERSION.SDK_INT >= 29) getSystemService(RoleManager::class.java).isRoleHeld(RoleManager.ROLE_ASSISTANT)
        else Settings.Secure.getString(contentResolver, "assistant")?.contains(packageName) == true

    private fun ignoringBattery() = getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName)

    private fun open(intent: Intent) = runCatching { startActivity(intent) }

    private fun brainConfigured() =
        NeroApp.settings.apiKey.isNotBlank() || NeroApp.settings.provider == Provider.OPENAI_COMPAT

    // ================================================================ Shell

    @Composable
    private fun App(tick: Int) {
        var tab by rememberSaveable { mutableStateOf(Tab.HOME) }
        Scaffold(
            containerColor = Bg,
            bottomBar = {
                NavigationBar(containerColor = Surface1) {
                    Tab.entries.forEach { t ->
                        NavigationBarItem(
                            selected = tab == t, onClick = { tab = t },
                            icon = { Icon(t.icon, null) }, label = { Text(t.label) },
                            colors = NavigationBarItemDefaults.colors(
                                selectedIconColor = Bg, indicatorColor = Sky,
                                unselectedIconColor = Muted, unselectedTextColor = Muted, selectedTextColor = Sky,
                            ),
                        )
                    }
                }
            },
        ) { pad ->
            Box(Modifier.padding(pad).fillMaxSize()) {
                when (tab) {
                    Tab.HOME -> HomeTab(tick) { tab = Tab.SETTINGS }
                    Tab.MEMORY -> MemoryTab()
                    Tab.SETTINGS -> SettingsTab(tick)
                }
            }
        }
    }

    // ================================================================ Início

    @Composable
    private fun HomeTab(tick: Int, goToSettings: () -> Unit) {
        val ui by NeroApp.controller.state.collectAsState()
        val wake by WakeWordService.running.collectAsState()
        val steps = setupSteps(tick)
        val done = steps.count { it.done }

        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Spacer(Modifier.height(28.dp))
            HeroMascot(ui.phase, asleep = !wake && ui.phase == Phase.IDLE)
            Spacer(Modifier.height(8.dp))
            Text("Nero", fontSize = 32.sp, fontWeight = FontWeight.Bold, color = Color.White)
            StatusPill(ui.phase, wake)
            Spacer(Modifier.height(14.dp))
            SleepToggle(wake)

            Spacer(Modifier.height(22.dp))
            BigMicButton(ui.phase)
            Spacer(Modifier.height(10.dp))
            Text(
                if (wake) "Toque no botão ou diga \"${NeroApp.settings.wakeWord.replaceFirstChar { it.uppercase() }}\""
                else "Toque no botão para falar",
                color = Muted, fontSize = 14.sp,
            )

            Spacer(Modifier.height(22.dp))
            if (done < steps.size) {
                SetupBanner(done, steps.size, goToSettings)
                Spacer(Modifier.height(16.dp))
            }

            SuggestionChips()
            Spacer(Modifier.height(16.dp))
            TypeBox()

            if (ui.lines.isNotEmpty()) {
                Spacer(Modifier.height(18.dp))
                Conversation(ui.lines, ui.partial)
            }
            Spacer(Modifier.height(24.dp))
        }
    }

    @Composable
    private fun HeroMascot(phase: Phase, asleep: Boolean) {
        val inf = rememberInfiniteTransition(label = "hero")
        val breathe by inf.animateFloat(1f, 1.04f, infiniteRepeatable(tween(1800, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "b")
        val glow by inf.animateFloat(0.25f, 0.55f, infiniteRepeatable(tween(1400), RepeatMode.Reverse), label = "g")
        val active = phase != Phase.IDLE
        Box(Modifier.size(190.dp), contentAlignment = Alignment.Center) {
            Box(
                Modifier.fillMaxSize().clip(CircleShape).background(
                    Brush.radialGradient(listOf((if (active) Sky else Navy).copy(alpha = glow), Color.Transparent)),
                ),
            )
            Image(
                painterResource(R.drawable.nero_mascot), "Nero",
                Modifier.size(160.dp).graphicsLayer {
                    scaleX = breathe; scaleY = breathe; alpha = if (asleep) 0.45f else 1f
                },
            )
            if (asleep) {
                val drift by inf.animateFloat(0f, -10f, infiniteRepeatable(tween(1600), RepeatMode.Reverse), label = "z")
                Text(
                    "z Z", color = Sky, fontSize = 26.sp, fontWeight = FontWeight.Bold,
                    modifier = Modifier.align(Alignment.TopEnd).padding(end = 18.dp, top = 10.dp)
                        .graphicsLayer { translationY = drift * density },
                )
            }
        }
    }

    /** Seletor grande Dormindo | Acordado (escuta da palavra de ativação). */
    @Composable
    private fun SleepToggle(awake: Boolean) {
        fun set(on: Boolean) {
            if (on == awake) return
            NeroPower.setAwake(this, on)?.let { Toast.makeText(this, it, Toast.LENGTH_LONG).show() }
        }
        Row(
            Modifier.clip(RoundedCornerShape(50)).background(Surface1).padding(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            listOf(
                Triple(false, Icons.Filled.Bedtime, "Dormindo"),
                Triple(true, Icons.Filled.Hearing, "Acordado"),
            ).forEach { (on, icon, label) ->
                val selected = on == awake
                val color = if (on) Ok else Sky
                Row(
                    Modifier.clip(RoundedCornerShape(50))
                        .background(if (selected) color.copy(alpha = 0.18f) else Color.Transparent)
                        .clickable { set(on) }
                        .padding(horizontal = 18.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(icon, null, tint = if (selected) color else Muted, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(label, color = if (selected) color else Muted, fontSize = 15.sp,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal)
                }
            }
        }
    }

    @Composable
    private fun StatusPill(phase: Phase, wake: Boolean) {
        val (label, color) = when (phase) {
            Phase.IDLE -> (if (wake) "Escutando em segundo plano" else "Dormindo · microfone livre") to (if (wake) Ok else Muted)
            Phase.LISTENING -> "Ouvindo…" to Sky
            Phase.THINKING -> "Pensando…" to Color(0xFFFFC46B)
            Phase.SPEAKING -> "Falando…" to Color.White
            Phase.CONFIRMING -> "Aguardando sua confirmação" to Crimson
        }
        Row(
            Modifier.padding(top = 6.dp).background(color.copy(alpha = 0.12f), RoundedCornerShape(50))
                .padding(horizontal = 14.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.size(8.dp).background(color, CircleShape))
            Spacer(Modifier.width(8.dp))
            Text(label, color = color, fontSize = 13.sp, fontWeight = FontWeight.Medium)
        }
    }

    @Composable
    private fun BigMicButton(phase: Phase) {
        val idle = phase == Phase.IDLE
        val inf = rememberInfiniteTransition(label = "mic")
        val pulse by inf.animateFloat(1f, if (idle) 1f else 1.12f, infiniteRepeatable(tween(700), RepeatMode.Reverse), label = "p")
        Box(
            Modifier.size(84.dp).graphicsLayer { scaleX = pulse; scaleY = pulse }
                .clip(CircleShape)
                .background(Brush.linearGradient(if (idle) listOf(Sky, Navy) else listOf(Crimson, Color(0xFF8E2A35))))
                .clickable { if (idle) NeroApp.controller.startVoiceSession() else NeroApp.controller.cancel() },
            contentAlignment = Alignment.Center,
        ) {
            Icon(if (idle) Icons.Filled.Mic else Icons.Filled.Stop, if (idle) "Falar" else "Parar", tint = Color.White, modifier = Modifier.size(38.dp))
        }
    }

    @Composable
    private fun SetupBanner(done: Int, total: Int, onClick: () -> Unit) {
        Card(
            onClick = onClick, modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = Surface2), shape = RoundedCornerShape(18.dp),
        ) {
            Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.RocketLaunch, null, tint = Sky)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text("Termine a configuração", color = Color.White, fontWeight = FontWeight.SemiBold)
                    Text("$done de $total prontos · toque para continuar", color = Muted, fontSize = 13.sp)
                    Spacer(Modifier.height(8.dp))
                    LinearProgressIndicator(
                        progress = { done / total.toFloat() },
                        modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(50)),
                        color = Sky, trackColor = Surface1,
                    )
                }
                Icon(Icons.Filled.ChevronRight, null, tint = Muted)
            }
        }
    }

    @Composable
    private fun SuggestionChips() {
        val ideas = listOf(
            "🎵 Toca uma música" to "Toca uma música animada",
            "⏰ Alarme 7h" to "Cria um alarme para as 7 da manhã",
            "🔦 Lanterna" to "Liga a lanterna",
            "🧠 O que você sabe?" to "O que você sabe sobre mim?",
            "⏱️ Timer 5 min" to "Timer de 5 minutos",
        )
        Column(Modifier.fillMaxWidth()) {
            Text("Experimente", color = Muted, fontSize = 13.sp, modifier = Modifier.padding(bottom = 8.dp))
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ideas.forEach { (label, cmd) ->
                    AssistChip(
                        onClick = { if (brainConfigured()) NeroApp.controller.submitText(cmd) },
                        label = { Text(label) },
                        colors = AssistChipDefaults.assistChipColors(containerColor = Surface1, labelColor = Color.White),
                        border = AssistChipDefaults.assistChipBorder(true, borderColor = Surface2),
                    )
                }
            }
        }
    }

    @Composable
    private fun TypeBox() {
        var text by remember { mutableStateOf("") }
        fun send() { if (text.isNotBlank()) { NeroApp.controller.submitText(text.trim()); text = "" } }
        OutlinedTextField(
            value = text, onValueChange = { text = it },
            modifier = Modifier.fillMaxWidth(),
            placeholder = { Text("Ou digite um comando…", color = Muted) },
            singleLine = true, shape = RoundedCornerShape(16.dp),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
            keyboardActions = KeyboardActions(onSend = { send() }),
            trailingIcon = {
                if (text.isNotBlank()) IconButton(onClick = { send() }) { Icon(Icons.AutoMirrored.Filled.Send, "Enviar", tint = Sky) }
            },
        )
    }

    @Composable
    private fun Conversation(lines: List<Line>, partial: String) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Conversa recente", color = Muted, fontSize = 13.sp)
            lines.takeLast(8).forEach { l ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = if (l.fromUser) Arrangement.End else Arrangement.Start) {
                    Text(
                        l.text, color = if (l.fromUser) Bg else Color.White, fontSize = 15.sp,
                        modifier = Modifier.widthIn(max = 290.dp)
                            .background(
                                if (l.fromUser) Sky else Surface2,
                                RoundedCornerShape(18.dp, 18.dp, if (l.fromUser) 4.dp else 18.dp, if (l.fromUser) 18.dp else 4.dp),
                            )
                            .padding(horizontal = 14.dp, vertical = 9.dp),
                    )
                }
            }
            if (partial.isNotBlank()) Text("… $partial", color = Muted, fontSize = 14.sp, modifier = Modifier.align(Alignment.End))
        }
    }

    // ================================================================ Memória

    @Composable
    private fun MemoryTab() {
        val memory = NeroApp.memory
        val items by memory.items.collectAsState()
        var learn by remember { mutableStateOf(NeroApp.settings.learnEnabled) }
        var confirmClear by remember { mutableStateOf(false) }
        val kinds = mapOf(
            "alias" to ("Apelidos" to Icons.Filled.Badge),
            "preference" to ("Preferências" to Icons.Filled.Favorite),
            "routine" to ("Rotinas" to Icons.Filled.Schedule),
            "fact" to ("Sobre você" to Icons.Filled.Person),
        )

        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            PageTitle("Memória", "O que o Nero lembra sobre você. Fica só no seu celular.")

            SectionCard {
                ToggleRow(
                    Icons.Filled.AutoAwesome, "Aprender com meu uso",
                    "Ele nota o que você sempre pede e pergunta antes de guardar.", learn,
                ) { learn = it; NeroApp.settings.learnEnabled = it }
                if (memory.pending.isNotEmpty()) {
                    Text(
                        "💡 ${memory.pending.size} sugestão(ões) para perguntar na próxima conversa",
                        color = Sky, fontSize = 13.sp, modifier = Modifier.padding(top = 8.dp),
                    )
                }
            }

            if (items.isEmpty()) {
                SectionCard {
                    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(Icons.Outlined.Lightbulb, null, tint = Muted, modifier = Modifier.size(36.dp))
                        Spacer(Modifier.height(8.dp))
                        Text("Nada guardado ainda", color = Color.White, fontWeight = FontWeight.SemiBold)
                        Text(
                            "Diga \"lembra que a mãe é a Maria\" ou só use o Nero normalmente — ele vai sugerindo.",
                            color = Muted, fontSize = 13.sp, textAlign = TextAlign.Center,
                        )
                    }
                }
            } else {
                kinds.forEach { (kind, meta) ->
                    val group = items.filter { it.kind == kind }.sortedByDescending { it.updatedAt }
                    if (group.isNotEmpty()) SectionCard {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(meta.second, null, tint = Sky, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(meta.first, color = Color.White, fontWeight = FontWeight.SemiBold)
                        }
                        Spacer(Modifier.height(6.dp))
                        group.forEach { m ->
                            Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text(m.key.replace('_', ' ').replaceFirstChar { it.uppercase() }, color = Muted, fontSize = 12.sp)
                                    Text(m.value, color = Color.White, fontSize = 15.sp)
                                    if (m.source == "learned") Text("aprendido", color = Sky, fontSize = 11.sp)
                                }
                                IconButton(onClick = { memory.delete(m.id) }) {
                                    Icon(Icons.Outlined.Delete, "Apagar", tint = Muted)
                                }
                            }
                        }
                    }
                }
            }

            Text("${memory.actionCount()} ações no histórico de uso", color = Muted, fontSize = 12.sp)
            OutlinedButton(
                onClick = { if (confirmClear) { memory.clearAll(); confirmClear = false } else confirmClear = true },
                modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp),
            ) {
                Icon(Icons.Outlined.DeleteForever, null, tint = if (confirmClear) Crimson else Muted)
                Spacer(Modifier.width(8.dp))
                Text(if (confirmClear) "Toque de novo para apagar TUDO" else "Apagar memória e histórico",
                    color = if (confirmClear) Crimson else Color.White)
            }
        }
    }

    // ================================================================ Ajustes

    private data class Step(
        val icon: ImageVector, val title: String, val why: String, val done: Boolean, val action: () -> Unit,
    )

    @SuppressLint("BatteryLife")
    @Composable
    private fun setupSteps(tick: Int): List<Step> {
        val perms = buildList {
            add(Manifest.permission.RECORD_AUDIO); add(Manifest.permission.READ_CONTACTS)
            add(Manifest.permission.CALL_PHONE); add(Manifest.permission.SEND_SMS)
            add(Manifest.permission.READ_CALENDAR); add(Manifest.permission.ACCESS_COARSE_LOCATION)
            if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
        }
        var permTick by remember { mutableIntStateOf(0) }
        val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { permTick++ }
        val model by NeroApp.vosk.state.collectAsState()
        key(tick, permTick) {}
        val missing = perms.filterNot { has(it) }
        val modelTitle = when (val m = model) {
            is VoskEngine.ModelState.Downloading -> "Baixando voz offline… ${m.percent}%"
            is VoskEngine.ModelState.Failed -> "Voz offline (falhou — tocar p/ tentar)"
            else -> "Voz offline"
        }
        return listOf(
            Step(Icons.Filled.Key, "Cérebro (IA)", "Cole a chave da IA logo abaixo", brainConfigured()) {},
            Step(Icons.Filled.Mic, "Permissões", "Microfone, contatos, ligação, SMS, agenda e local", missing.isEmpty()) {
                launcher.launch(missing.toTypedArray())
            },
            Step(Icons.Filled.PictureInPicture, "Aparecer sobre apps", "Mostra o Nero por cima de qualquer tela", Settings.canDrawOverlays(this)) {
                open(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            },
            Step(Icons.Filled.TouchApp, "Acessibilidade", "Para tocar em botões (play, enviar)", NeroAccessibilityService.isOn) {
                open(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            },
            Step(Icons.Filled.Notifications, "Ler notificações", "Para ler e responder notificações por voz", NeroNotificationListener.isEnabled(this)) {
                open(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
            },
            Step(Icons.Filled.PowerSettingsNew, "Assistente padrão", "Segurar o power chama o Nero", isDefaultAssistant()) {
                open(Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS)).onFailure { open(Intent(Settings.ACTION_VOICE_INPUT_SETTINGS)) }
            },
            Step(Icons.Filled.BatteryChargingFull, "Bateria sem restrição", "Para não ser fechado em segundo plano", ignoringBattery()) {
                open(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
            },
            Step(Icons.Filled.CloudDownload, modelTitle, "Para ouvir \"Nero\" sem internet (~32 MB)", model is VoskEngine.ModelState.Ready) {
                if (model !is VoskEngine.ModelState.Downloading) lifecycleScope.launch { NeroApp.vosk.downloadModel() }
            },
        )
    }

    @Composable
    private fun SettingsTab(tick: Int) {
        val steps = setupSteps(tick)
        val done = steps.count { it.done }
        val wakeRunning by WakeWordService.running.collectAsState()
        val model by NeroApp.vosk.state.collectAsState()

        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            PageTitle("Ajustes", if (done == steps.size) "Tudo pronto ✓" else "$done de ${steps.size} itens prontos")

            // Configuração
            SectionCard {
                SectionLabel("Configuração")
                LinearProgressIndicator(
                    progress = { done / steps.size.toFloat() },
                    modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp).height(6.dp).clip(RoundedCornerShape(50)),
                    color = if (done == steps.size) Ok else Sky, trackColor = Surface2,
                )
                steps.forEach { s -> StepRow(s) }
            }

            BrainSection()

            // Voz
            SectionCard {
                SectionLabel("Voz")
                val s = NeroApp.settings
                ToggleRow(
                    Icons.Filled.RecordVoiceOver, "Ativar dizendo \"${s.wakeWord}\"",
                    "Reconhecido no celular, sem internet", wakeRunning,
                    enabled = model is VoskEngine.ModelState.Ready && has(Manifest.permission.RECORD_AUDIO),
                ) { on ->
                    NeroPower.setAwake(this@MainActivity, on)?.let { Toast.makeText(this@MainActivity, it, Toast.LENGTH_LONG).show() }
                }
                var greet by remember { mutableStateOf(s.greetOnWake) }
                ToggleRow(Icons.Filled.WavingHand, "Responder \"Pode falar, tô aqui\"", "Desligado: só um bip", greet) {
                    greet = it; s.greetOnWake = it
                }
                var gstt by remember { mutableStateOf(s.geminiStt) }
                ToggleRow(Icons.Filled.Translate, "Entender português + inglês", "Transcreve com o Gemini (nomes de músicas certinhos)", gstt) {
                    gstt = it; s.geminiStt = it
                }
                Text("Reconhecedor atual: ${NeroApp.speech.engineName()}", color = Muted, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))
            }
            Spacer(Modifier.height(12.dp))
        }
    }

    @Composable
    private fun StepRow(s: Step) {
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                .clickable(enabled = !s.done) { s.action() }.padding(vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier.size(36.dp).background(if (s.done) Ok.copy(alpha = 0.15f) else Surface2, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(if (s.done) Icons.Filled.Check else s.icon, null, tint = if (s.done) Ok else Sky, modifier = Modifier.size(18.dp))
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(s.title, color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                Text(s.why, color = Muted, fontSize = 12.sp)
            }
            if (!s.done) Text("Ativar", color = Sky, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
        }
    }

    @Composable
    private fun BrainSection() {
        val s = NeroApp.settings
        var provider by remember { mutableStateOf(s.provider) }
        var key by remember(provider) { mutableStateOf(s.apiKey) }
        var url by remember(provider) { mutableStateOf(s.baseUrl) }
        var model by remember(provider) { mutableStateOf(s.model) }
        var wake by remember { mutableStateOf(s.wakeWord) }
        var showKey by remember { mutableStateOf(false) }
        var advanced by remember { mutableStateOf(false) }
        var status by remember { mutableStateOf<Pair<Boolean, String>?>(null) }
        var testing by remember { mutableStateOf(false) }
        val scope = rememberCoroutineScope()

        fun save() {
            s.apiKey = key; s.model = model; s.baseUrl = url
            val wakeChanged = wake.trim().lowercase() != s.wakeWord
            s.wakeWord = wake
            if (wakeChanged && WakeWordService.running.value) {
                WakeWordService.stop(this@MainActivity); WakeWordService.start(this@MainActivity)
            }
        }

        SectionCard {
            SectionLabel("Cérebro (IA)")
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Provider.entries.forEach { p ->
                    FilterChip(
                        selected = provider == p,
                        onClick = { s.provider = p; provider = p; status = null },
                        label = { Text(when (p) { Provider.GEMINI -> "Gemini"; Provider.ANTHROPIC -> "Claude"; Provider.OPENAI_COMPAT -> "Hermes / outro" }) },
                        colors = FilterChipDefaults.filterChipColors(selectedContainerColor = Sky, selectedLabelColor = Bg),
                    )
                }
            }
            OutlinedTextField(
                key, { key = it; status = null }, Modifier.fillMaxWidth(),
                label = { Text(if (provider == Provider.OPENAI_COMPAT) "Chave (opcional)" else "Chave da API") },
                singleLine = true, shape = RoundedCornerShape(14.dp),
                visualTransformation = if (showKey) VisualTransformation.None else PasswordVisualTransformation(),
                trailingIcon = {
                    IconButton(onClick = { showKey = !showKey }) {
                        Icon(if (showKey) Icons.Filled.VisibilityOff else Icons.Filled.Visibility, "Mostrar", tint = Muted)
                    }
                },
            )
            if (provider == Provider.GEMINI) {
                Text(
                    "Chave grátis em aistudio.google.com/apikey",
                    color = Sky, fontSize = 12.sp,
                    modifier = Modifier.padding(top = 4.dp).clickable { open(Intent(Intent.ACTION_VIEW, Uri.parse("https://aistudio.google.com/apikey"))) },
                )
            }

            TextButton(onClick = { advanced = !advanced }) {
                Icon(if (advanced) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore, null)
                Text("Avançado")
            }
            AnimatedVisibility(advanced) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(model, { model = it }, Modifier.fillMaxWidth(), label = { Text("Modelo") }, singleLine = true, shape = RoundedCornerShape(14.dp))
                    OutlinedTextField(url, { url = it }, Modifier.fillMaxWidth(), label = { Text("URL base") }, singleLine = true, shape = RoundedCornerShape(14.dp))
                    OutlinedTextField(wake, { wake = it }, Modifier.fillMaxWidth(), label = { Text("Palavra de ativação") }, singleLine = true, shape = RoundedCornerShape(14.dp))
                    if (provider == Provider.OPENAI_COMPAT) Text(
                        "Hermes Agent: rode `hermes gateway` com API_SERVER_ENABLED=true e use http://IP-do-servidor:8642/v1/ (só na rede local/VPN).",
                        color = Muted, fontSize = 12.sp,
                    )
                }
            }

            Row(Modifier.fillMaxWidth().padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Button(onClick = { save(); status = true to "Salvo" }, modifier = Modifier.weight(1f), shape = RoundedCornerShape(14.dp)) {
                    Text("Salvar")
                }
                OutlinedButton(
                    onClick = {
                        save(); testing = true; status = null
                        scope.launch {
                            status = try {
                                withContext(Dispatchers.IO) {
                                    LlmClient.from(s).chat(listOf(ChatMsg.User("Responda só: ok")), emptyList())
                                }
                                true to "Conectado ✓"
                            } catch (e: Exception) {
                                false to (e.message?.take(90) ?: "Falhou")
                            }
                            testing = false
                        }
                    },
                    modifier = Modifier.weight(1f), shape = RoundedCornerShape(14.dp), enabled = !testing,
                ) {
                    if (testing) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp) else Text("Testar conexão")
                }
            }
            status?.let { (ok, msg) ->
                Text(msg, color = if (ok) Ok else Crimson, fontSize = 13.sp, modifier = Modifier.padding(top = 6.dp))
            }
        }
    }

    // ================================================================ Componentes

    @Composable
    private fun PageTitle(title: String, subtitle: String) {
        Column(Modifier.padding(top = 8.dp, bottom = 4.dp)) {
            Text(title, fontSize = 28.sp, fontWeight = FontWeight.Bold, color = Color.White)
            Text(subtitle, color = Muted, fontSize = 14.sp)
        }
    }

    @Composable
    private fun SectionLabel(text: String) {
        Text(text.uppercase(), color = Muted, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 1.sp)
    }

    @Composable
    private fun SectionCard(content: @Composable ColumnScope.() -> Unit) {
        Card(
            Modifier.fillMaxWidth(), shape = RoundedCornerShape(20.dp),
            colors = CardDefaults.cardColors(containerColor = Surface1),
        ) { Column(Modifier.padding(16.dp), content = content) }
    }

    @Composable
    private fun ToggleRow(
        icon: ImageVector, title: String, subtitle: String, checked: Boolean,
        enabled: Boolean = true, onChange: (Boolean) -> Unit,
    ) {
        Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, null, tint = Sky, modifier = Modifier.size(22.dp))
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(title, color = Color.White, fontSize = 15.sp)
                Text(subtitle, color = Muted, fontSize = 12.sp)
            }
            Switch(
                checked = checked, onCheckedChange = onChange, enabled = enabled,
                colors = SwitchDefaults.colors(checkedTrackColor = Sky, checkedThumbColor = Bg),
            )
        }
    }
}
