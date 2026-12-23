# Nova Mobile (2 GB RAM Local-First Android AI Voice Assistant)

**Nova Mobile** is a lightweight, native Kotlin + XML Android voice assistant targeting **Android 9+ (API 28+)** engineered specifically for **2 GB RAM, CPU-only** devices.

## Key Features

1. **Local 0.5B AI Engine (2 GB RAM Safe):**
   - Default model: `Qwen2.5-0.5B-Instruct-Q4_K_M.gguf` (~386 MB).
   - Dual local backend: On-device `llama.cpp` JNI wrapper (`app/src/main/cpp/llama_jni.cpp`) OR local Termux `llama-server` (`127.0.0.1:8080`) / Ollama (`127.0.0.1:11434`).
   - Enforces `n_ctx = 1024` (max `2048`), `n_batch = 128`, `n_threads = 4`, `mmap = true`, `mlock = false`, single model loaded at a time, 3-minute idle auto-unload, and `onTrimMemory` auto-unload.
   - Anti-gibberish hardening: strict incremental UTF-8 decoding (Hindi Devanagari, Hinglish, English, emojis), `repeat_penalty = 1.15`, `frequency_penalty = 0.35`, `presence_penalty = 0.25`, `top_p = 0.9`, and live repetition-loop breaker that excludes corrupted messages from SQLite chat history.

2. **Mandatory First-Launch Permission & Offline Model Setup Wizard:**
   - Auto-launches on first open (or whenever required permissions are missing).
   - One-tap **Grant All Permissions** runs runtime batch permissions (`RECORD_AUDIO`, `POST_NOTIFICATIONS`, optional Phone/Contacts) and sequentially chains Special Permissions (`SYSTEM_ALERT_WINDOW`, `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`, optional Accessibility Service) with automatic `onResume()` advancement.
   - Built-in `.part`-safe downloaders for **Qwen2.5-0.5B GGUF** (with live `Ping -> OK` self-test & RAM display) and **Offline Vosk STT models** (Indian English ~36 MB, Hindi ~42 MB, US English ~40 MB) + **Live Mic Level Tester**.

3. **Bulk "Import API Keys from Text" & Multi-Key Auto-Failover:**
   - Available in both the Setup Wizard and **Settings → Cloud AI Keys**.
   - Supports Clipboard paste and `.txt` file import; auto-classifies Gemini (`AIza...`), Groq (`gsk_...`), OpenRouter (`sk-or-...`), Anthropic (`sk-ant-...`), xAI (`xai-...`), OpenAI (`sk-...`), and labeled Cloudflare Token + Account ID.
   - Deduplicates keys, stores multiple backup keys per provider, rotates automatically on HTTP 429/401/402/403/timeout, and includes **Test All Imported Keys**.

4. **Visual Web-Photo Explainer ("Explain With Photos"):**
   - Zero-API-key photo engine using **Wikipedia REST Summary API**, **Wikimedia Commons MediaWiki API** (640 px thumbnails, custom `User-Agent`), and **Openverse API** fallback.
   - Bounded low-memory Coil image cache (max 10% heap, RGB_565), horizontal swipeable photo strips in chat & floating overlay, and full-screen **pinch-to-zoom** viewer.

5. **Strict Single Wake Word (`OpenNova` Only), Voice, AMOLED UI & Automation:**
   - Responds **exclusively** to `"OpenNova"` / `"open nova"` (no `"Nova"`, `"Hey Nova"`, `"Mira"`, or `"Mere Bete"`).
   - Offline Vosk primary STT (`AudioRecord` 16 kHz PCM mono) + Android `SpeechRecognizer` fallback + native Hindi/Indian-English `TextToSpeech` + `ToneGenerator` chimes.
   - Pure AMOLED UI with glowing animated **NOVA Orb**, live RAM/CPU meter, Quick Q&A / Visual Mode / Cloud-First toggles, minimal **Floating Voice Pop-Up** when backgrounded, and offline utilities (apps, flashlight, Wi-Fi, volume, alarms, timers, battery/storage, SQLite notes).

## Automatic Release APK Build (GitHub Actions)

1. Push the contents of this ZIP to the root of a GitHub repository.
2. GitHub Actions (`.github/workflows/build-apk.yml`) automatically runs JDK 17 + Android SDK + Gradle 8.7:
   - Executes unit tests (`gradle testDebugUnitTest`)
   - Signs & builds `NovaMobile-release.apk` (`gradle assembleRelease`)
   - Uploads `NovaMobile-Release-APK` as a workflow artifact (and attaches it to a GitHub Release on `v*` tags or manual `workflow_dispatch`).
3. *(Optional)* Add `NOVA_KEYSTORE_BASE64`, `NOVA_KEYSTORE_PASSWORD`, `NOVA_KEY_ALIAS`, and `NOVA_KEY_PASSWORD` to Repository Secrets to sign with your permanent release key.

## Optional: Running Local 0.5B Server in Termux

```bash
llama-server -m Qwen2.5-0.5B-Instruct-Q4_K_M.gguf --host 127.0.0.1 --port 8080 -c 1024 -b 128 -t 4 --mmap
```

Or enable native on-device JNI compilation by cloning `llama.cpp` into `app/src/main/cpp/llama.cpp` and setting `nova.enableNativeLlama=true` in `gradle.properties`.
