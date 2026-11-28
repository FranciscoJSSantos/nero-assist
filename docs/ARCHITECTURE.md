# Architecture

Nero is a single-module Android app (Kotlin, Jetpack Compose, minSdk 26, targetSdk 35). No backend: the phone talks directly to the LLM provider you configure.

## Session lifecycle

```mermaid
sequenceDiagram
    autonumber
    participant U as User
    participant W as WakeWordService (Vosk)
    participant C as AssistantController
    participant A as Agent
    participant L as LLM
    participant T as Tools

    U->>W: "Nero"
    W->>C: onWake()
    C->>C: pause wake word · take audio focus (music pauses)
    C->>U: "Pode falar, tô aqui."
    U->>C: "toca Humble do Kendrick"
    C->>A: handle(text)
    loop until the model answers in text (max 12 steps)
        A->>L: system prompt + memory + history + tool specs
        L-->>A: tool call
        A->>A: confirmation gate (if sensitive → ask user)
        A->>T: run(args)
        T-->>A: result · logged to usage journal
    end
    A-->>C: short reply
    C->>U: TTS — reopens mic if it was a question
    C->>C: maybe ask one pending memory suggestion
    C->>C: release audio focus · resume wake word · learner runs in background
```

## Components

### Wake word — `voice/VoskEngine.kt`
- Small Portuguese Vosk model (~32 MB), downloaded on first run.
- Constrained grammar: the wake word, `ok <wake word>`, ~30 **decoy words** that absorb similar-sounding speech, and `[unk]`.
- Own `AudioRecord` loop using `VOICE_COMMUNICATION` with `AcousticEchoCanceler` + `NoiseSuppressor`, so the phone’s own music interferes less.
- Accepts a hit only above a word-level confidence (`0.60`, or `0.45` while music is playing).

### Speech-to-text — `voice/SpeechInput.kt`, `voice/GeminiTranscriber.kt`
- **Gemini mode** (default): records with a simple energy-based VAD, sends a WAV to `generateContent` and asks for a verbatim transcript that keeps English names in English.
- **Android mode**: `SpeechRecognizer` bound **explicitly** to a third-party service (Google/Samsung), because becoming the system assistant can repoint the default recognizer to Nero’s own stub. Enables pt-BR/en-US language switching on Android 14+ and forwards n-best alternatives to the agent.
- **Vosk fallback** when nothing else is available.

### Agent — `agent/Agent.kt`
- Classic tool-calling loop over a provider-agnostic message model (`llm/LlmClient.kt`).
- The system prompt is built per turn: date/time, battery, installed music players, accessibility state and the **memory block**.
- `execute()` enforces the **confirmation gate** and logs every action to the usage journal.

### Tools — `tools/`
- Declared with a tiny JSON-Schema DSL (`schema`, `str`, `int`, `bool`).
- Android intents wherever possible (alarms, calendar, maps, calls, SMS).
- Accessibility for everything else: generic `read_screen` / `tap` / `type_text` / `scroll`, and targeted automation such as pressing *send* in WhatsApp or *play* on the first YouTube Music result.
- `play_music` verifies that audio is actually playing (`AudioManager.isMusicActive`) before reporting success.

### Memory — `data/Memory.kt`, `agent/MemoryLearner.kt`
- `MemoryStore`: typed items (`alias`, `preference`, `routine`, `fact`), pending suggestions, rejected keys — persisted atomically as JSON in app-private storage.
- Usage journal (`actions.jsonl`): request, tool, redacted args, success flag; capped and trimmed.
- `MemoryLearner`: after enough new actions, sends the journal to the LLM and gets back up to 3 suggestions. They are **never saved directly**: the controller asks at most one per conversation (rate-limited) and stores it only on “yes”. A “no” blocks that key from being suggested again.
- Tools `remember`, `forget`, `list_memories` let the user manage memory by voice.

### System integration — `service/`
- `WakeWordService`: foreground service (`microphone` type) with a silent, non-repeating notification.
- `NeroVoiceInteractionService` + session: makes Nero selectable as the default digital assistant.
- `NeroAccessibilityService`: screen tree dump with stable ids, clicks (with gesture fallback), text input, scrolling, global actions.
- `NeroNotificationListener`: on-demand snapshot of active notifications (MessagingStyle-aware), replies through the notification’s `RemoteInput`, dismisses by key. Short ids (`[1]`, `[2]`…) stay stable between a read and a reply.
- `AccessibilityGuard`: re-enables the accessibility service when OEMs (HyperOS) turn it off after updates.

### UI — `ui/`
- `MainActivity`: setup checklist, memory manager, brain configuration, text input.
- `ConversationActivity`: full-screen mascot animated by phase, mic level and TTS word boundaries; continuous conversation while visible.
- `OverlayView`: non-focusable floating card shown when another app is in front.

## Adding a tool

```kotlin
class WeatherTool : Tool(
    "get_weather",
    "Returns the current weather for a city.",
    schema("city" to str("City name"), required = listOf("city")),
) {
    override suspend fun run(ctx: ToolContext, args: JsonObject): String {
        val city = args.req("city")
        return "Sunny, 28°C in $city"
    }
    // Optional: return a prompt to require confirmation.
    // override fun confirmation(ctx: ToolContext, args: JsonObject): String? = "Proceed?"
}
```

Register it in `ToolRegistry.all` — the agent picks it up automatically.
