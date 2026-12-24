package com.novamobile.app.data

import android.content.Context
import android.content.SharedPreferences

class PrefsManager(context: Context) {
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences("nova_mobile_prefs", Context.MODE_PRIVATE)

    var isSetupComplete: Boolean
        get() = prefs.getBoolean("setup_complete", false)
        set(value) = prefs.edit().putBoolean("setup_complete", value).apply()

    var quickAnswerMode: Boolean
        get() = prefs.getBoolean("quick_answer_mode", true)
        set(value) = prefs.edit().putBoolean("quick_answer_mode", value).apply()

    var visualModeForced: Boolean
        get() = prefs.getBoolean("visual_mode_forced", false)
        set(value) = prefs.edit().putBoolean("visual_mode_forced", value).apply()

    var cloudFirst: Boolean
        get() = prefs.getBoolean("cloud_first", false)
        set(value) = prefs.edit().putBoolean("cloud_first", value).apply()

    var extendedContext2048: Boolean
        get() = prefs.getBoolean("extended_ctx_2048", false)
        set(value) = prefs.edit().putBoolean("extended_ctx_2048", value).apply()

    var speakReplies: Boolean
        get() = prefs.getBoolean("speak_replies", true)
        set(value) = prefs.edit().putBoolean("speak_replies", value).apply()

    var wakeWordServiceEnabled: Boolean
        get() = prefs.getBoolean("wake_service_enabled", false)
        set(value) = prefs.edit().putBoolean("wake_service_enabled", value).apply()

    var localEndpointUrl: String
        get() = prefs.getString("local_endpoint", "http://127.0.0.1:8080") ?: "http://127.0.0.1:8080"
        set(value) = prefs.edit().putString("local_endpoint", value.trim().trimEnd('/')).apply()

    var ollamaModelName: String
        get() = prefs.getString("ollama_model", "qwen2.5:0.5b") ?: "qwen2.5:0.5b"
        set(value) = prefs.edit().putString("ollama_model", value.trim()).apply()

    var installedVoskModelDir: String?
        get() = prefs.getString("vosk_model_dir", null)
        set(value) = prefs.edit().putString("vosk_model_dir", value).apply()

    var installedGgufPath: String?
        get() = prefs.getString("gguf_model_path", null)
        set(value) = prefs.edit().putString("gguf_model_path", value).apply()

    var selectedLocalModelId: String
        get() = prefs.getString("selected_local_model_id", LocalAiModelOption.QWEN_0_5B.name)
            ?: LocalAiModelOption.QWEN_0_5B.name
        set(value) = prefs.edit().putString("selected_local_model_id", value).apply()

    var selectedVoskModelId: String
        get() = prefs.getString("selected_vosk_model_id", "INDIAN_ENGLISH") ?: "INDIAN_ENGLISH"
        set(value) = prefs.edit().putString("selected_vosk_model_id", value).apply()

    var onlineHinglishMic: Boolean
        get() = prefs.getBoolean("online_hinglish_mic", true)
        set(value) = prefs.edit().putBoolean("online_hinglish_mic", value).apply()

    var blindAccessibleMode: Boolean
        get() = prefs.getBoolean("blind_accessible_mode", false)
        set(value) = prefs.edit().putBoolean("blind_accessible_mode", value).apply()

    var confirmSensitiveActions: Boolean
        get() = prefs.getBoolean("confirm_sensitive_actions", true)
        set(value) = prefs.edit().putBoolean("confirm_sensitive_actions", value).apply()

    var autoCloudAgentOverride: Boolean
        get() = prefs.getBoolean("auto_cloud_agent_override", true)
        set(value) = prefs.edit().putBoolean("auto_cloud_agent_override", value).apply()
}
