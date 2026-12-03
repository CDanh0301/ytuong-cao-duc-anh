package com.example.test2.data.local.prefs

import android.content.Context
import android.content.SharedPreferences
import com.example.test2.BuildConfig
import com.example.test2.config.RuntimeConfigHolder

data class CloudAiConfig(
    val apiKey: String,
    val modelName: String,
    val customEndpoint: String,
    val isEnabled: Boolean,
    val proxyBaseUrl: String = CloudAiDefaults.PROXY_BASE_URL
) {
    fun isCloudReady(): Boolean = isEnabled &&
        (proxyBaseUrl.isNotBlank() || customEndpoint.isNotBlank() || apiKey.isNotBlank())
}

object CloudAiDefaults {
    val PROXY_BASE_URL: String
        get() = BuildConfig.CLOUD_AI_PROXY_URL.trim()
    const val HARDCODED_MODEL_NAME = "gemini-3.5-flash-lite"
    const val DEFAULT_MODEL = "gemini-3.5-flash-lite"
    const val DEFAULT_EMBEDDING_MODEL = "gemini-embedding-2"

    fun effectiveModelName(): String =
        RuntimeConfigHolder.currentConfig().cloudAiModelName.trim().ifBlank { DEFAULT_MODEL }

    fun effectiveEmbeddingModel(): String =
        RuntimeConfigHolder.currentConfig().cloudAiEmbeddingModel.trim().ifBlank { DEFAULT_EMBEDDING_MODEL }
}

/**
 * Local SharedPreferences data source for Cloud AI (Proxy / Gemini) configuration.
 * Never embeds hardcoded API keys in client source code.
 */
class CloudAiPrefsDataSource(context: Context) {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun getConfig(): CloudAiConfig {
        val proxyBaseUrl = CloudAiDefaults.PROXY_BASE_URL
        val apiKey = prefs.getString(KEY_API_KEY, "") ?: ""
        var modelName = CloudAiDefaults.effectiveModelName()
        if (modelName.contains("1.5") || modelName.contains("2.0") || modelName.contains("2.5")) {
            modelName = CloudAiDefaults.DEFAULT_MODEL
        }
        val customEndpoint = prefs.getString(KEY_CUSTOM_ENDPOINT, "") ?: ""
        val isEnabled = if (!hasUserConsent()) {
            false
        } else if (proxyBaseUrl.isNotBlank()) {
            true
        } else {
            prefs.getBoolean(KEY_ENABLED, apiKey.isNotBlank() || customEndpoint.isNotBlank())
        }
        return CloudAiConfig(
            apiKey = apiKey,
            modelName = modelName,
            customEndpoint = customEndpoint,
            isEnabled = isEnabled,
            proxyBaseUrl = proxyBaseUrl
        )
    }

    /** Cloud AI stays off until the user accepts the in-app disclosure (Google Play User Data policy). */
    fun hasUserConsent(): Boolean = prefs.getBoolean(KEY_USER_CONSENT, false)

    fun hasAnsweredConsent(): Boolean = prefs.contains(KEY_USER_CONSENT)

    fun setUserConsent(granted: Boolean) {
        prefs.edit().putBoolean(KEY_USER_CONSENT, granted).commit()
    }

    fun saveConfig(
        apiKey: String,
        modelName: String = CloudAiDefaults.DEFAULT_MODEL,
        customEndpoint: String = "",
        isEnabled: Boolean = true
    ) {
        prefs.edit().apply {
            putString(KEY_API_KEY, apiKey.trim())
            putString(KEY_MODEL_NAME, modelName.trim())
            putString(KEY_CUSTOM_ENDPOINT, customEndpoint.trim())
            putBoolean(KEY_ENABLED, isEnabled)
            apply()
        }
    }

    companion object {
        private const val PREFS_NAME = "cloud_ai_settings"
        private const val KEY_API_KEY = "gemini_api_key"
        private const val KEY_MODEL_NAME = "gemini_model_name"
        private const val KEY_CUSTOM_ENDPOINT = "custom_endpoint"
        private const val KEY_USER_CONSENT = "cloud_ai_user_consent"
        private const val KEY_ENABLED = "cloud_ai_enabled"
    }
}
