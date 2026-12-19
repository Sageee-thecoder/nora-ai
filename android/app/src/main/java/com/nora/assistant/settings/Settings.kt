package com.nora.assistant.settings

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

data class Settings(
    val apiKey: String = "",
    val modelId: String = DEFAULT_MODEL,
    val wakeWord: String = "hey_jarvis",
) {
    companion object {
        const val DEFAULT_MODEL = "gemini-3.1-flash-live-preview"
        val MODELS = listOf(
            "gemini-3.1-flash-live-preview",
            "gemini-2.5-flash-native-audio-preview-12-2025",
            "gemini-3.8-live",
            "gemini-live-1",
            "gemini-4-live",
        )
        val WAKE_WORDS = listOf("hey_jarvis", "alexa")
    }
}

object SettingsStore {
    private val _settings = MutableStateFlow(Settings())
    val settings: StateFlow<Settings> = _settings

    private var prefs: SharedPreferences? = null

    fun init(context: Context) {
        if (prefs != null) return
        val masterKey = MasterKey.Builder(context)
            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
            .build()
        prefs = EncryptedSharedPreferences.create(
            context,
            "nora_settings",
            masterKey,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
        )
        _settings.value = Settings(
            apiKey = prefs?.getString("api_key", "") ?: "",
            modelId = prefs?.getString("model_id", Settings.DEFAULT_MODEL) ?: Settings.DEFAULT_MODEL,
            wakeWord = prefs?.getString("wake_word", "hey_jarvis") ?: "hey_jarvis",
        )
    }

    fun setApiKey(key: String) {
        prefs?.edit()?.putString("api_key", key.trim())?.apply()
        _settings.value = _settings.value.copy(apiKey = key.trim())
    }

    fun setModel(modelId: String) {
        prefs?.edit()?.putString("model_id", modelId)?.apply()
        _settings.value = _settings.value.copy(modelId = modelId)
    }

    fun setWakeWord(name: String) {
        prefs?.edit()?.putString("wake_word", name)?.apply()
        _settings.value = _settings.value.copy(wakeWord = name)
    }
}
