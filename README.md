# Nova Mobile v1.0.6 (Translucent Glass Cockpit HUD — 100% Standalone)

- **Phone-Sized Glass Cockpit UI:** Pure `#000000` AMOLED background with chamfered translucent ice-cyan glass bezels (`CockpitGlassDrawable`), top centered live clock/date bezel (`TextClock`), holographic concentric iris reticle orb (`NovaOrbView`) framed by corner L-brackets, compact operational side cards (no CPU/RAM telemetry), single continuous SQLite memory chat, and a bottom circular glass icon dock.
- **Translucent Frosted Wake-Word Popup:** Chamfered dark ocean-glass floating overlay with Android 12+ cross-window frosted blur (`FLAG_BLUR_BEHIND` when supported) showing only AI thinking/live status, explanation pictures, and scrollable answer captions — zero CPU/RAM data.
- **100% Standalone Local 0.5B Engine:** Built-in `libnova_llama.so` (JNI) with chunked prompt decoding, code-safe repetition breaker, and R8 ProGuard callback safety.
- **Strict Wake Word:** `OpenNova` only (via offline Vosk).
- **Circle-to-Search Screen Vision:** Say *"Open Nova, tell me what is this"* (Android 11+ Accessibility screenshot + Gemini 3.5 Flash-Lite / Groq / OpenRouter Vision failover).
