package com.nero.assist.agent

import android.content.Context
import android.util.Log
import com.nero.assist.data.Settings
import com.nero.assist.tools.Text
import android.content.Intent
import com.nero.assist.ui.ConversationActivity
import com.nero.assist.ui.OverlayView
import com.nero.assist.voice.SpeechInput
import com.nero.assist.voice.Speaker
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

enum class Phase { IDLE, LISTENING, THINKING, SPEAKING, CONFIRMING }

data class Line(val fromUser: Boolean, val text: String)

data class UiState(
    val phase: Phase = Phase.IDLE,
    val partial: String = "",
    val status: String = "",
    val confirmPrompt: String? = null,
    val lines: List<Line> = emptyList(),
    /** nível do microfone 0..1 (animação "ouvindo") */
    val level: Float = 0f,
    /** incrementa a cada palavra falada pelo TTS (animação "falando") */
    val wordTick: Int = 0,
)

/**
 * Orquestra uma sessão de voz: ouvir → pensar (agente) → falar → (se for pergunta) ouvir de novo.
 */
class AssistantController(
    private val context: Context,
    private val settings: Settings,
    private val speech: SpeechInput,
    private val speaker: Speaker,
    private val agent: Agent,
    private val memory: com.nero.assist.data.MemoryStore,
    private val learner: MemoryLearner,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val _state = MutableStateFlow(UiState())
    val state: StateFlow<UiState> = _state

    /** true enquanto uma sessão usa o microfone (o wake word fica pausado). */
    private val _sessionActive = MutableStateFlow(false)
    val sessionActive: StateFlow<Boolean> = _sessionActive

    /** Tela principal do Nero aberta: o wake word pausa (lá se usa o botão do microfone). */
    private val _mainVisible = MutableStateFlow(false)
    fun setMainVisible(v: Boolean) { _mainVisible.value = v }

    /** O serviço de wake word fica pausado quando isto é true. */
    val wakePaused: kotlinx.coroutines.flow.Flow<Boolean> =
        kotlinx.coroutines.flow.combine(_sessionActive, _mainVisible) { a, b -> a || b }

    private var job: Job? = null
    private var pendingConfirm: CompletableDeferred<Boolean>? = null
    private val overlay by lazy { OverlayView(context, this) }

    val busy get() = job?.isActive == true

    /** true enquanto a tela de conversa está na frente: a conversa continua sem precisar chamar de novo. */
    @Volatile private var conversationVisible = false

    init {
        speaker.onWord = { set { copy(wordTick = wordTick + 1) } }
    }

    fun setConversationVisible(visible: Boolean) {
        conversationVisible = visible
        if (visible) overlay.hide() else if (busy) overlay.show()
    }

    private fun openConversationScreen() {
        runCatching {
            context.startActivity(
                Intent(context, ConversationActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT),
            )
        }.onFailure { overlay.show() }
    }

    /** Sem chave de API não adianta abrir a conversa: avisa e não faz nada. */
    private fun configured(): Boolean {
        val ok = settings.apiKey.isNotBlank() || settings.provider == com.nero.assist.data.Provider.OPENAI_COMPAT
        if (!ok) android.widget.Toast.makeText(context, "Nero: configure a chave da IA no app", android.widget.Toast.LENGTH_LONG).show()
        return ok
    }

    fun startVoiceSession() {
        if (busy || !configured()) return
        job = scope.launch { session(null) }
    }

    fun submitText(text: String) {
        if (!configured()) return
        job?.cancel()
        job = scope.launch { session(text) }
    }

    fun cancel() {
        pendingConfirm?.complete(false)
        job?.cancel()
        speaker.stop()
    }

    fun answerConfirmation(yes: Boolean) { pendingConfirm?.complete(yes) }

    private fun set(block: UiState.() -> UiState) = _state.update(block)
    private fun addLine(fromUser: Boolean, text: String) =
        set { copy(lines = (lines + Line(fromUser, text)).takeLast(30), partial = "") }

    private suspend fun session(initialText: String?) {
        _sessionActive.value = true
        val focus = requestFocus() // pausa a música enquanto conversamos
        if (!conversationVisible) openConversationScreen()
        speaker.rate = settings.speechRate
        try {
            var pending = initialText
            for (turn in 0 until 8) {
                // Ao acordar por voz/botão: saudação curta no lugar do bip.
                val greet = pending == null && turn == 0 && settings.greetOnWake
                if (greet) {
                    set { copy(phase = Phase.SPEAKING, status = "") }
                    speaker.speak(GREETINGS.random())
                }
                val text = pending ?: listenUser(beep = !greet) ?: break
                pending = null
                addLine(true, text)
                if (isStop(text)) { speaker.speak("Ok."); break }

                set { copy(phase = Phase.THINKING, status = "Pensando…") }
                val reply = try {
                    val alts = lastAlternatives.also { lastAlternatives = emptyList() }
                    val forAgent = if (alts.isEmpty()) text
                    else "$text (transcrição por voz; alternativas ouvidas: ${alts.joinToString(" | ")})"
                    agent.handle(forAgent, confirmer) { ev ->
                        if (ev is AgentEvent.ToolStarted) set { copy(status = "Executando ${ev.name}…") }
                    }
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.e("Nero", "agent", e)
                    "Tive um problema para pensar: ${e.message?.take(120)}"
                }
                addLine(false, reply)
                set { copy(phase = Phase.SPEAKING, status = "") }
                speaker.speak(reply)
                // Na tela de conversa o papo continua; fora dela, só se o Nero fez uma pergunta.
                if (!reply.trimEnd().endsWith("?") && !conversationVisible) break
            }
            askPendingSuggestion()
        } finally {
            set { copy(phase = Phase.IDLE, status = "", partial = "", confirmPrompt = null) }
            _sessionActive.value = false
            focus?.let { audio.abandonAudioFocusRequest(it) } // a música volta a tocar
            scope.launch { learner.maybeLearn() } // aprende em segundo plano com o que acabou de acontecer
            scope.launch { delay(1800); if (!busy) overlay.hide() }
        }
    }

    /** Hipóteses alternativas da última fala, repassadas à IA. */
    private var lastAlternatives: List<String> = emptyList()

    /** No fim da conversa, pergunta (no máximo) uma memória que o Nero notou. */
    private suspend fun askPendingSuggestion() {
        if (!settings.learnEnabled) return
        val s = memory.nextSuggestion() ?: return
        val yes = confirmer.confirm(s.question)
        memory.answerSuggestion(s, yes)
        speaker.speak(if (yes) "Guardado." else "Beleza, não guardo.")
    }

    private val audio = context.getSystemService(android.media.AudioManager::class.java)

    /** Foco de áudio "transitório exclusivo": players pausam e retomam sozinhos quando liberamos. */
    private fun requestFocus(): android.media.AudioFocusRequest? {
        val req = android.media.AudioFocusRequest.Builder(android.media.AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE)
            .setAudioAttributes(
                android.media.AudioAttributes.Builder()
                    .setUsage(android.media.AudioAttributes.USAGE_ASSISTANT)
                    .setContentType(android.media.AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build(),
            )
            .setOnAudioFocusChangeListener { }
            .build()
        return if (audio.requestAudioFocus(req) == android.media.AudioManager.AUDIOFOCUS_REQUEST_GRANTED) req else null
    }

    private suspend fun listenUser(beep: Boolean = true): String? {
        set { copy(phase = Phase.LISTENING, status = "Ouvindo…", partial = "") }
        if (beep) { speaker.beep(); delay(180) }
        val r = speech.listen(
            onPartial = { p -> set { copy(partial = p) } },
            onLevel = { l -> set { copy(level = l) } },
        )
        set { copy(level = 0f) }
        return when (r) {
            is SpeechInput.Result.Text -> { lastAlternatives = r.alternatives; r.text }
            SpeechInput.Result.Silence -> null
            is SpeechInput.Result.Error -> {
                speaker.speak("Não consegui usar o microfone: ${r.message}")
                null
            }
        }
    }

    private val confirmer = Confirmer { prompt ->
        val deferred = CompletableDeferred<Boolean>()
        pendingConfirm = deferred
        set { copy(phase = Phase.CONFIRMING, confirmPrompt = prompt, status = "Confirmação") }
        addLine(false, prompt)
        speaker.speak(prompt)
        val voice = scope.launch {
            repeat(2) {
                set { copy(partial = "") }
                speaker.beep()
                val r = speech.listen(
                    onPartial = { p -> set { copy(partial = p) } },
                    onLevel = { l -> set { copy(level = l) } },
                )
                if (r is SpeechInput.Result.Text) {
                    val yes = parseYesNo(r.text)
                    if (yes != null) { deferred.complete(yes); return@launch }
                    speaker.speak("Diga sim ou não.")
                }
            }
        }
        val result = withTimeoutOrNull(30_000) { deferred.await() } ?: false
        voice.cancel()
        pendingConfirm = null
        addLine(true, if (result) "Sim" else "Não")
        set { copy(phase = Phase.THINKING, confirmPrompt = null, status = if (result) "Executando…" else "Cancelado") }
        result
    }

    companion object {
        private val GREETINGS = listOf(
            "Pode falar, tô aqui.", "Tô aqui, pode falar.", "Pode dizer.", "Fala, tô ouvindo.", "Sim?",
        )

        private val NO = setOf("nao", "cancela", "cancelar", "negativo", "pare", "deixa", "espera")
        private val YES = setOf(
            "sim", "pode", "confirmo", "confirma", "manda", "envia", "ok", "okay", "claro", "isso",
            "positivo", "faz", "bora", "certo", "yes", "beleza", "liga", "vai",
        )

        fun parseYesNo(text: String): Boolean? {
            val words = Text.norm(text).split(" ")
            return when {
                words.any { it in NO } -> false
                words.any { it in YES } -> true
                else -> null
            }
        }

        fun isStop(text: String) = Text.norm(text) in setOf("cancela", "cancelar", "nada", "esquece", "deixa pra la", "obrigado", "valeu")
    }
}
