# Nova Mobile v1.0 (100% Standalone Android AI Voice Assistant)

- **100% Standalone Local 0.5B Engine:** Bundles `libnova_llama.so` (modern 2026 `llama.cpp` JNI API) directly in the APK for `arm64-v8a` — zero Termux required.
- **Strict Wake Word:** `OpenNova` only (via offline Vosk).
- **Circle-to-Search Screen Vision:** Say *"Open Nova, tell me what is this"* (Android 11+ Accessibility screenshot + Gemini 3.5 Flash-Lite / Groq / OpenRouter Vision failover).
- **Bulk API Key Importer:** Supports `api_keys_backup.txt` multi-line blocks (`AQ.`, `cfut_`, `gsk_`) and `.env` formats, skipping placeholders automatically.
- **Visual Web-Photo Explainer:** Zero-API-key Wikipedia, Wikimedia Commons, and Openverse photo strips + pinch-to-zoom viewer.
