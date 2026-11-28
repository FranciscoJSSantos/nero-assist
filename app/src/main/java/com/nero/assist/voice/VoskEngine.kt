package com.nero.assist.voice

import android.content.Context
import android.util.Log
import com.nero.assist.llm.Http
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Request
import org.vosk.Model
import org.vosk.Recognizer
import org.vosk.android.RecognitionListener
import org.vosk.android.SpeechService
import java.io.File
import java.util.zip.ZipInputStream
import kotlin.coroutines.resume

/**
 * Vosk offline: detecta a palavra de ativação ("nero") e serve de STT reserva.
 * Modelo pequeno em português (~32 MB) baixado na primeira execução.
 */
class VoskEngine(private val context: Context) {

    sealed class ModelState {
        data object Missing : ModelState()
        data class Downloading(val percent: Int) : ModelState()
        data object Ready : ModelState()
        data class Failed(val error: String) : ModelState()
    }

    companion object {
        const val MODEL_URL = "https://alphacephei.com/vosk/models/vosk-model-small-pt-0.3.zip"
        private const val SAMPLE_RATE = 16000f
        private const val WAKE_CONFIDENCE = 0.60
        private const val WAKE_CONFIDENCE_MUSIC = 0.45
    }

    private val modelDir = File(context.filesDir, "vosk-model")
    private val _state = MutableStateFlow<ModelState>(if (isModelReady()) ModelState.Ready else ModelState.Missing)
    val state: StateFlow<ModelState> = _state

    @Volatile private var model: Model? = null
    private var wakeService: SpeechService? = null

    fun isModelReady() = File(modelDir, "final.mdl").exists() || File(modelDir, "am/final.mdl").exists()

    suspend fun downloadModel() = withContext(Dispatchers.IO) {
        if (isModelReady()) { _state.value = ModelState.Ready; return@withContext }
        try {
            _state.value = ModelState.Downloading(0)
            val tmp = File(context.cacheDir, "vosk.zip")
            Http.client.newCall(Request.Builder().url(MODEL_URL).build()).execute().use { resp ->
                if (!resp.isSuccessful) error("HTTP ${resp.code}")
                val body = resp.body ?: error("sem corpo")
                val total = body.contentLength().coerceAtLeast(1)
                tmp.outputStream().use { out ->
                    body.byteStream().use { input ->
                        val buf = ByteArray(64 * 1024)
                        var read = 0L
                        while (true) {
                            val n = input.read(buf); if (n < 0) break
                            out.write(buf, 0, n); read += n
                            _state.value = ModelState.Downloading((read * 100 / total).toInt())
                        }
                    }
                }
            }
            val staging = File(context.filesDir, "vosk-staging").apply { deleteRecursively(); mkdirs() }
            ZipInputStream(tmp.inputStream()).use { zip ->
                var e = zip.nextEntry
                while (e != null) {
                    // remove a pasta raiz do zip (vosk-model-small-pt-0.3/...)
                    val rel = e.name.substringAfter('/', "")
                    if (rel.isNotEmpty() && !rel.contains("..")) {
                        val f = File(staging, rel)
                        if (e.isDirectory) f.mkdirs() else { f.parentFile?.mkdirs(); f.outputStream().use { zip.copyTo(it) } }
                    }
                    e = zip.nextEntry
                }
            }
            modelDir.deleteRecursively()
            staging.renameTo(modelDir)
            tmp.delete()
            _state.value = if (isModelReady()) ModelState.Ready else ModelState.Failed("modelo incompleto")
        } catch (t: Throwable) {
            Log.e("Nero", "download vosk", t)
            _state.value = ModelState.Failed(t.message ?: t.toString())
        }
    }

    /** Carrega o modelo (lento: chame fora da main thread). */
    fun warmup() { if (isModelReady()) model() }

    private fun model(): Model {
        model?.let { return it }
        synchronized(this) {
            return model ?: Model(modelDir.absolutePath).also { model = it }
        }
    }

    // ---------------- Wake word ----------------

    /**
     * Começa a ouvir continuamente; chama [onWake] ao ouvir "nero" ou "ok nero".
     * Palavras "isca" absorvem falas/sons parecidos (senão o Vosk força tudo a virar "nero"),
     * e exigimos confiança alta no resultado final.
     */
    fun startWake(wakeWord: String, onWake: () -> Unit) {
        stopWake()
        val distractors = listOf(
            "não", "né", "é", "eu", "ela", "ele", "era", "zero", "negro", "nem", "mero", "quero", "certo",
            "perto", "sério", "agora", "cara", "tá", "ok", "sim", "oi", "isso", "aqui", "então", "tipo",
            "vero", "nelo", "nervo",
        ).filter { it != wakeWord }
        val grammar = JsonArray(
            (listOf(wakeWord, "ok $wakeWord") + distractors + "[unk]").map { JsonPrimitive(it) },
        ).toString()
        val rec = Recognizer(model(), SAMPLE_RATE, grammar).apply { setWords(true) }
        val main = android.os.Handler(android.os.Looper.getMainLooper())
        val audio = context.getSystemService(android.media.AudioManager::class.java)
        var last = 0L

        fun handle(hypothesis: String) {
            val words = runCatching { Json.parseToJsonElement(hypothesis).jsonObject["result"] as? JsonArray }
                .getOrNull() ?: return
            // Com música tocando a confiança cai: aceitamos um pouco menos.
            val minConf = if (audio.isMusicActive) WAKE_CONFIDENCE_MUSIC else WAKE_CONFIDENCE
            val hit = words.map { it.jsonObject }.firstOrNull { w ->
                w["word"]?.jsonPrimitive?.contentOrNull == wakeWord &&
                    (w["conf"]?.jsonPrimitive?.contentOrNull?.toDoubleOrNull() ?: 0.0) >= minConf
            }
            if (hit != null && System.currentTimeMillis() - last > 2500) {
                last = System.currentTimeMillis()
                Log.i("Nero", "wake word (min $minConf): $hypothesis")
                onWake()
            } else if (words.isNotEmpty()) {
                Log.d("Nero", "wake ignorado (min $minConf): $hypothesis")
            }
        }

        // Captura própria (em vez do SpeechService do Vosk) para ligar cancelamento de eco e supressão de ruído:
        // assim o som que o próprio celular toca (música) atrapalha bem menos.
        //
        // IMPORTANTE: como assistente padrão + acessibilidade, o Android dá prioridade ao Nero no microfone
        // e os outros apps (áudio do WhatsApp, gravador…) recebem SILÊNCIO. Então o Nero cede: quando outro
        // app começa a gravar, fechamos a captura na hora e só reabrimos depois que ele terminar.
        val flag = java.util.concurrent.atomic.AtomicBoolean(true)
        val mySession = java.util.concurrent.atomic.AtomicInteger(-1)
        val othersRecording = java.util.concurrent.atomic.AtomicBoolean(false)
        fun othersNow() = runCatching {
            audio.activeRecordingConfigurations.any { it.clientAudioSessionId != mySession.get() }
        }.getOrDefault(false)
        val recCallback = object : android.media.AudioManager.AudioRecordingCallback() {
            override fun onRecordingConfigChanged(configs: MutableList<android.media.AudioRecordingConfiguration>) {
                othersRecording.set(configs.any { it.clientAudioSessionId != mySession.get() })
            }
        }
        audio.registerAudioRecordingCallback(recCallback, main)

        @android.annotation.SuppressLint("MissingPermission")
        fun open(): Pair<android.media.AudioRecord, List<android.media.audiofx.AudioEffect>>? {
            val minBuf = android.media.AudioRecord.getMinBufferSize(
                16000, android.media.AudioFormat.CHANNEL_IN_MONO, android.media.AudioFormat.ENCODING_PCM_16BIT,
            )
            val ar = android.media.AudioRecord(
                android.media.MediaRecorder.AudioSource.VOICE_COMMUNICATION, 16000,
                android.media.AudioFormat.CHANNEL_IN_MONO, android.media.AudioFormat.ENCODING_PCM_16BIT,
                maxOf(minBuf, 8192),
            )
            if (ar.state != android.media.AudioRecord.STATE_INITIALIZED) { ar.release(); return null }
            val effects = buildList {
                if (android.media.audiofx.AcousticEchoCanceler.isAvailable())
                    android.media.audiofx.AcousticEchoCanceler.create(ar.audioSessionId)?.let { it.enabled = true; add(it) }
                if (android.media.audiofx.NoiseSuppressor.isAvailable())
                    android.media.audiofx.NoiseSuppressor.create(ar.audioSessionId)?.let { it.enabled = true; add(it) }
            }
            mySession.set(ar.audioSessionId)
            ar.startRecording()
            return ar to effects
        }
        fun close(h: Pair<android.media.AudioRecord, List<android.media.audiofx.AudioEffect>>?) {
            h ?: return
            runCatching { h.first.stop() }
            h.second.forEach { runCatching { it.release() } }
            h.first.release()
            mySession.set(-1)
        }

        val t = Thread({
            var h: Pair<android.media.AudioRecord, List<android.media.audiofx.AudioEffect>>? = null
            try {
                val buf = ShortArray(2048)
                while (flag.get()) {
                    if (h == null) {
                        // Outro app gravando: espera ele terminar (e mais um respiro) antes de reabrir.
                        if (othersNow()) { othersRecording.set(true); Thread.sleep(400); continue }
                        if (othersRecording.getAndSet(false)) { Thread.sleep(1200); if (othersNow()) continue }
                        h = open()
                        if (h == null) { Thread.sleep(2000); continue }
                        Log.i("Nero", "wake: microfone aberto (AEC/NS = ${h.second.map { it.javaClass.simpleName }})")
                        rec.reset()
                    }
                    if (othersRecording.get()) {
                        Log.i("Nero", "wake: outro app gravando — cedendo o microfone")
                        close(h); h = null; continue
                    }
                    val n = h.first.read(buf, 0, buf.size)
                    if (n > 0 && rec.acceptWaveForm(buf, n)) {
                        val r = rec.result
                        main.post { if (flag.get()) handle(r) }
                    }
                }
            } catch (_: InterruptedException) {
            } catch (e: Exception) {
                Log.e("Nero", "wake loop", e)
            } finally {
                close(h)
                main.post { runCatching { audio.unregisterAudioRecordingCallback(recCallback) } }
                rec.close()
            }
        }, "nero-wake")
        wakeLoop = flag to t
        t.start()
    }

    private var wakeLoop: Pair<java.util.concurrent.atomic.AtomicBoolean, Thread>? = null

    fun stopWake() {
        wakeService?.let { runCatching { it.stop(); it.shutdown() } }
        wakeService = null
        wakeLoop?.let { (flag, thread) -> flag.set(false); runCatching { thread.join(1500) } }
        wakeLoop = null
    }

    // ---------------- STT reserva ----------------

    suspend fun transcribeOnce(onPartial: (String) -> Unit): SpeechInput.Result {
        if (!isModelReady()) return SpeechInput.Result.Error("Sem reconhecedor de voz: baixe o modelo offline no app.")
        return withContext(Dispatchers.Main) {
            suspendCancellableCoroutine { cont ->
                val rec = Recognizer(model(), SAMPLE_RATE)
                val svc = SpeechService(rec, SAMPLE_RATE)
                fun done(r: SpeechInput.Result) {
                    runCatching { svc.stop(); svc.shutdown() }
                    if (cont.isActive) cont.resume(r)
                }
                fun parse(h: String?, key: String) =
                    runCatching { Json.parseToJsonElement(h!!).jsonObject[key]?.jsonPrimitive?.contentOrNull }.getOrNull()
                svc.startListening(object : RecognitionListener {
                    override fun onPartialResult(hypothesis: String?) { parse(hypothesis, "partial")?.takeIf { it.isNotBlank() }?.let(onPartial) }
                    override fun onResult(hypothesis: String?) {
                        val t = parse(hypothesis, "text")
                        if (!t.isNullOrBlank()) done(SpeechInput.Result.Text(t))
                    }
                    override fun onFinalResult(hypothesis: String?) {
                        val t = parse(hypothesis, "text")
                        done(if (t.isNullOrBlank()) SpeechInput.Result.Silence else SpeechInput.Result.Text(t))
                    }
                    override fun onError(exception: Exception?) { done(SpeechInput.Result.Error(exception?.message ?: "erro")) }
                    override fun onTimeout() { done(SpeechInput.Result.Silence) }
                }, 8000)
                cont.invokeOnCancellation { runCatching { svc.stop(); svc.shutdown() } }
            }
        }
    }
}
