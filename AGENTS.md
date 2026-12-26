# AGENTS.md — Nova Mobile (`com.novamobile.app`)

Guidelines and non-negotiable constraints for every development session on **Nova Mobile**, a hands-free voice and assistive personal Android assistant built for blind and hands-free users.

## 1. Repository & Working Rules
- Do **not** rewrite working modules from scratch; make minimal, focused, well-tested changes.
- Preserve existing comments and docstrings unrelated to your changes.
- Never commit keystores (`*.jks`, `*.keystore`), secrets, `app/src/main/cpp/llama.cpp/`, or CI-downloaded native binaries (`app/src/main/jniLibs/arm64-v8a/*.so`). Note: `app/src/main/java/com/k2fsa/sherpa/onnx/Tts.kt` (v1.10.46) is already tracked in git and refreshed by CI.
- Note: the repo ships `gradle/wrapper/gradle-wrapper.properties` (Gradle `8.7`) without a `gradlew` wrapper script; CI invokes `gradle` directly.

## 2. Non-Negotiable Build, Signing & Performance Rules
- **Package & SDK:** `com.novamobile.app`, Kotlin + XML, `minSdk = 28`, `targetSdk = 34`, `compileSdk = 34`, `abiFilters = ["arm64-v8a"]`.
- **Java / Kotlin Target:** Java 17 / JVM target 17.
- **In-Place Updates:** Currently transitioning from `versionCode = 27` (`versionName = "2.4.0"`) → `versionCode = 28` (`versionName = "2.5.0"`). **ALWAYS** increment `versionCode` on every release so signed APKs install directly as an update without wiping SQLite chat history, encrypted API keys, or downloaded voice packs.
- **GitHub Actions CI/CD:** Preserve `.github/workflows/build-apk.yml` and its permanent release keystore signing (`NOVA_KEYSTORE_PATH`, `NOVA_KEYSTORE_PASSWORD`, `NOVA_KEY_ALIAS`, `NOVA_KEY_PASSWORD`, sourced from `NOVA_KEYSTORE_BASE64` secret with local fallback).
- **CRITICAL — Sherpa-ONNX Pin:** Keep `SHERPA_VER="v1.10.46"` pinned in `.github/workflows/build-apk.yml`. **NEVER** upgrade Sherpa-ONNX to `v2.0.x` (causes a `0 audio samples` espeak-ng regression on Piper VITS). Also note `Tts.kt` v1.10.46 does not take the v2-only `lexicon` arg.
- **Low-RAM Discipline (2 GB RAM safe):**
  - Keep `android:largeHeap="false"` in `app/src/main/AndroidManifest.xml`.
  - Keep Accessibility UI tree traversal strictly bounded (`maxNodes`, `maxDepth`).
  - Keep PDFBox (`com.tom-roush:pdfbox-android`) lazy-loaded.
  - Keep background listeners lightweight (no heavy processing in `onAccessibilityEvent`).
  - Unload native TTS memory on low-memory trim signals.

## 3. Core Architecture to Preserve (Do Not Break or Remove)
- **Offline Neural TTS (`voice/SherpaTtsEngine.kt`, `voice/NovaTtsManager.kt`, `voice/SherpaVoicePackManager.kt`, `voice/SarvamBulbulClient.kt`):**
  - Piper VITS Hindi (Rohan default) / Kokoro-82M via Sherpa-ONNX `v1.10.46`, streaming phrase-by-phrase through a single persistent `AudioTrack`.
  - Matra-safe Devanagari word splitting and `espeak-ng-data/phontab` validation.
  - `USAGE_ASSISTANCE_ACCESSIBILITY` (`STREAM_ACCESSIBILITY`) audio channel toggle (`useAccessibilityAudioStream`).
  - Android TTS fallback and optional Sarvam Bulbul cloud TTS (`LOCAL_FIRST` default vs `CLOUD_SARVAM`).
- **Offline STT & Screen-Off Wake Word (`voice/VoskWakeWordEngine.kt`, `voice/WakeWordMatcher.kt`, `voice/NovaWakeWordService.kt`, `voice/BootReceiver.kt`, `voice/VoskModelDownloader.kt`):**
  - Dual-language `"Wake up"` / `"Uth jao"` matching (English, Hinglish, Devanagari) with phonetic & partial-result triggers.
  - `foregroundServiceType="microphone"` with `PARTIAL_WAKE_LOCK` for screen-off listening and boot auto-restart.
- **Hybrid AI & Memory (`ai/AiOrchestrator.kt`, `ai/LocalLlamaEngine.kt`, `ai/CloudAiClient.kt`, `data/NovaDatabaseHelper.kt`, `data/HistoryMemoryRecall.kt`, `keys/ApiKeyStore.kt`):**
  - Local GGUF/Ollama + multi-provider cloud failover (Gemini, Groq, OpenRouter, Anthropic, xAI, OpenAI, Cloudflare).
  - Encrypted API keys and unlock PIN in `EncryptedSharedPreferences` (`ApiKeyStore.kt`).
  - Continuous SQLite chat memory with keyword recall.
  - Offline/online PDF (`PdfDocumentGenerator.kt`), TXT, image, and ZIP (`ZipArchiveBuilder.kt`) generation and reading (`DocumentReader.kt`).
  - Devanagari Hinglish output rule in `AiOrchestrator.buildSystemPrompt` (Hindi words in Devanagari, English/technical terms in Latin script).
  - Strict anti-hallucination rule: never claim or pretend to be playing media or executing phone actions when only replying with text.
- **Chat & Cockpit UI (`MainActivity.kt`, `ui/ChatAdapter.kt`, `LiveTalkActivity.kt`, `ui/NovaOrbView.kt`):**
  - AMOLED holographic glass cockpit UI.
  - Gemini-style bottom icon bar on every assistant bubble (Speaker replay, Copy, Save `.TXT`, Save `.PDF`) below a subtle divider, keeping only the minimal `// NOVA` header at the top.
  - Isolated rounded black code blocks (`res/layout/item_code_block.xml`) where ONLY fenced code sits inside the black boundary (language label top-left, Copy icon top-right, horizontal scroll), while normal prose stays outside.
  - Chat input bar containing a Dictate-to-Text Mic button (`btnDictateMic`) beside the Gemini Live-style `Live Talk` button (`btnLiveTalk` → `LiveTalkActivity.kt` continuous Listen → Think → Speak loop).
- **Assistive Service & Universal Controls (`automation/NovaAccessibilityService.kt`, `res/xml/nova_accessibility_config.xml`):**
  - Declared with `android:isAccessibilityTool="true"`, `android:intro`, `android:description`, `flagRequestAccessibilityButton`, `onInterrupt()` immediate speech stop, and `accessibilityEnabledOnce` so setup stops re-prompting once enabled.
  - Blind-friendly numbered screen reader (`"screen numbers"`), universal tap by number (`"tap 2"`), tap by label (`"tap Send"`), and percentage-based grid/region `dispatchGesture` taps (`"tap top right"`, `"tap grid 5"`).
- **Security & Specialized Workflows:**
  - **Payment & Sensitive-Action Gate (`automation/VoiceAgentController.kt`, `automation/MultiStepAgentDetector.kt`):** Always pause and require explicit spoken/text approval (`"Yes, proceed"`) before executing payments, UPI transfers, orders, deletions, or sending emails.
  - **Encrypted PIN & Voice Unlock (`automation/GuidedUnlockHelper.kt`, `keys/ApiKeyStore.kt`):** AES256-GCM encrypted numerical PIN in Settings; `"Wake up"` wakes the screen and `"Unlock phone"` attempts numeric keypad entry with a safe guided unlock fallback if the OEM lockscreen hides keypad nodes.
  - **Dedicated Gemini Notebook (`automation/GeminiNotebookHelper.kt`):** `"Ask Gemini ..."` opens or creates the single `"Nova Mobile"` notebook in Gemini (or opens the saved dedicated thread URL) instead of creating blank chats, pastes/sends the question, and reads the reply.
  - **Downloads PDF Pickup (`files/DownloadsPdfHelper.kt`):** `"Open latest downloaded PDF"` finds and opens the newest `.pdf` in `Downloads`.
- **Media Playback Routing (`automation/PhoneAutomationEngine.kt`, `automation/NovaAccessibilityService.kt`):**
  - Generic single-step `"play ..."` / `"chalao ..."` commands (excluding multi-step chained tasks and game requests) dispatch `MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH` with `EXTRA_MEDIA_FOCUS` + `SearchManager.QUERY`, routing audio/music/podcast requests to Spotify / YouTube Music and defaulting to YouTube, with a direct YouTube search URI fallback.
  - Optional `NovaAccessibilityService` follow-through auto-taps the top playable result if the launched media app lands on a search results screen instead of starting playback immediately.

## 4. Verification Before Every Commit
- Run unit tests: `gradle testDebugUnitTest --console=plain` (or `./gradlew test` if a wrapper is added).
- If Maven Central returns HTTP 429 locally, pass a temporary Gradle init script pointing at Google's Maven Central mirror (`https://maven-central.storage-download.googleapis.com/maven2/`) without modifying `settings.gradle.kts`.
- Confirm `versionCode` is incremented, `.github/workflows/build-apk.yml` still pins `SHERPA_VER="v1.10.46"`, and check `git status` / `git diff` before committing.
