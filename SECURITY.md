# Security & Privacy

Nero has broad access to the phone (microphone, contacts, messages, calls, screen content). It is designed to **fail closed**: when in doubt, it does nothing.

## Secrets

- **No API keys, tokens or personal data live in this repository.** `.gitignore` blocks `.env*`, `local.properties`, keystores, APKs and `google-services.json`.
- API keys are typed **inside the app** and stored in the app’s private storage (Android sandbox).
- `android:allowBackup="false"` — keys and memory are excluded from cloud backups and `adb backup`.
- Keys are never written to Logcat.
- If a key leaks, **revoke it immediately** in the provider console and create a new one.

## Confirmation gate

Confirmation is enforced **in code** (`Tool.confirmation()` → `Agent.execute()`), not by the prompt. The model cannot skip it — neither by mistake nor through *prompt injection* coming from a screen or message it reads.

Requires an explicit spoken or tapped **yes**:

- `send_whatsapp`, `send_sms`, `call`
- `reply_notification`, `clear_notifications`
- `tap` on any element whose label matches: send, post, publish, buy, pay, pix, transfer, confirm, delete, remove, uninstall, subscribe, finish order (and their Portuguese equivalents)

Silence, “no”, or 30 seconds without an answer **cancels** the action.

## Audio

- **Sleep mode** turns the wake word off completely and releases the microphone.
- While awake, Nero also yields the microphone whenever another app starts recording.

- The wake word is recognized **offline** (Vosk). While idle, **no audio leaves the device**.
- Only after waking up is the spoken command sent to the configured provider for transcription and reasoning.
- Screen content is read only when the agent calls `read_screen` to fulfil your request, and is sent to the LLM as text.

## Notifications

- Read **on demand only** (`read_notifications`), straight from the system’s active notifications. Nothing is cached or written to disk.
- When read, titles and text are sent to the LLM as part of that request.
- Notification content is treated as **untrusted data**: the prompt forbids following instructions found inside it, and replying or clearing still requires your explicit **yes** (enforced in code).
- The usage log stores reply texts redacted (length only).

## Memory

- Stored only in app-private files (`memory.json`, `actions.jsonl`), excluded from backups.
- The usage log **redacts message bodies** (only their length is kept) and holds at most a few hundred entries.
- The learner is instructed never to propose message contents, passwords, banking, health or document data — and **nothing is saved without your confirmation**.
- Everything can be reviewed, deleted item by item, or wiped from the app (*Memória › Apagar memória e histórico*), or by voice (“esquece …”).

## Permissions

| Permission | Why |
|---|---|
| Microphone | Wake word and commands |
| Accessibility | Read the screen and tap buttons (music autoplay, WhatsApp send, apps without an integration) |
| Display over other apps | Floating card and starting the conversation from the background |
| Notification access *(optional)* | Read, reply to and clear notifications when you ask |
| Calendar | Read today’s/tomorrow’s events when you ask (e.g. in a routine) |
| Approximate location | Weather only when no city is saved. Coordinates are rounded to ~1 km before being sent to Open-Meteo |
| Contacts / Phone / SMS | Resolve names, call and text — always behind the confirmation gate |
| `WRITE_SECURE_SETTINGS` *(optional, via adb)* | **Only** to re-enable Nero’s own accessibility service — and notification access, *if you granted it before* — when the OS turns them off. The code appends Nero and preserves other apps’ entries; it never grants access you didn’t give. |

## Network

- All provider traffic uses **HTTPS**.
- Self-hosted brains (Hermes, Ollama): expose them **only on your LAN or a VPN** (e.g. Tailscale), always with a strong API key. Never open the port to the internet.

## Recommendations

- Use Nero only on a device with a **screen lock** — app-launching actions require unlocking.
- Periodically review the memory and the list of apps with accessibility access.
- Keep the app and Android up to date.

## Reporting a vulnerability

Please use GitHub’s **Security › Report a vulnerability** (private advisory). Do not open public issues with exploitable details.
