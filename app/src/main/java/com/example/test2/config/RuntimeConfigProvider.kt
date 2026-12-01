package com.example.test2.config

import com.example.test2.BuildConfig
import com.example.test2.R
import com.example.test2.ai.cards.QualityFlags
import com.example.test2.util.AppLogger
import com.google.firebase.remoteconfig.FirebaseRemoteConfig
import com.google.firebase.remoteconfig.FirebaseRemoteConfigSettings
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Immutable snapshot of remote-tunable runtime configuration with safe in-app defaults.
 */
data class AppRuntimeConfig(
    val newContactExtractor: Boolean = true,
    val newAddressExtractor: Boolean = true,
    val sharedDecode: Boolean = true,
    val instantExtraction: Boolean = true,
    val reextractOnOpen: Boolean = true,
    val workerHardening: Boolean = true,
    val maxDecodePixels: Int = 4_000_000,
    val cloudAiModelName: String = "gemini-3.5-flash-lite",
    val cloudAiEmbeddingModel: String = "gemini-embedding-2",
    val geminiMinIntervalMs: Long = 4_800L,
    val workerBatchLimit: Int = 4,
    val workerMaxItemsPerRun: Int = 20,
    val earlyAccessUnlimited: Boolean = true,
    val freeAiScansQuota: Int = 50
)

/**
 * Clean Architecture boundary for dynamic runtime configuration.
 */
interface RuntimeConfigProvider {
    val configFlow: StateFlow<AppRuntimeConfig>
    fun currentConfig(): AppRuntimeConfig
    fun refreshAsync()
}

object DefaultRuntimeConfigProvider : RuntimeConfigProvider {
    private val _configFlow = MutableStateFlow(AppRuntimeConfig())
    override val configFlow: StateFlow<AppRuntimeConfig> = _configFlow.asStateFlow()
    override fun currentConfig(): AppRuntimeConfig = _configFlow.value
    override fun refreshAsync() = Unit
}

/**
 * Process-level holder allowing static utilities (QualityFlags, CloudAiDefaults, GeminiRateLimiter)
 * to consume live remote configuration while staying safe in JVM tests via [DefaultRuntimeConfigProvider].
 */
object RuntimeConfigHolder {
    @Volatile
    private var provider: RuntimeConfigProvider = DefaultRuntimeConfigProvider

    fun install(newProvider: RuntimeConfigProvider) {
        provider = newProvider
        applyToStaticFlags(newProvider.currentConfig())
    }

    fun getProvider(): RuntimeConfigProvider = provider

    fun currentConfig(): AppRuntimeConfig = provider.currentConfig()

    internal fun applyToStaticFlags(config: AppRuntimeConfig) {
        QualityFlags.NEW_CONTACT_EXTRACTOR = config.newContactExtractor
        QualityFlags.NEW_ADDRESS_EXTRACTOR = config.newAddressExtractor
        QualityFlags.SHARED_DECODE = config.sharedDecode
        QualityFlags.INSTANT_EXTRACTION = config.instantExtraction
        QualityFlags.REEXTRACT_ON_OPEN = config.reextractOnOpen
        QualityFlags.WORKER_HARDENING = config.workerHardening
        QualityFlags.maxDecodePixels = config.maxDecodePixels.coerceIn(1_000_000, 16_000_000)
        // CLOUD_PRIVACY_GATE remains strictly controlled on-device and is never disabled remotely.
    }
}

/**
 * Firebase Remote Config implementation backed by in-app defaults and asynchronous non-blocking fetches.
 */
class FirebaseRemoteConfigAdapter(
    private val remoteConfigProvider: () -> FirebaseRemoteConfig? = {
        try {
            FirebaseRemoteConfig.getInstance()
        } catch (_: Throwable) {
            null
        }
    }
) : RuntimeConfigProvider {

    private val _configFlow = MutableStateFlow(AppRuntimeConfig())
    override val configFlow: StateFlow<AppRuntimeConfig> = _configFlow.asStateFlow()

    init {
        configureAndLoadCached()
    }

    private fun configureAndLoadCached() {
        val rc = remoteConfigProvider() ?: return
        try {
            val minFetchIntervalSec = if (BuildConfig.DEBUG) 60L else 3600L
            val settings = FirebaseRemoteConfigSettings.Builder()
                .setMinimumFetchIntervalInSeconds(minFetchIntervalSec)
                .build()
            rc.setConfigSettingsAsync(settings)
            rc.setDefaultsAsync(R.xml.remote_config_defaults)
            publishSnapshot(rc)
        } catch (e: Exception) {
            AppLogger.w("RemoteConfig", "Failed initializing Firebase Remote Config defaults", e)
        }
    }

    override fun currentConfig(): AppRuntimeConfig = _configFlow.value

    override fun refreshAsync() {
        val rc = remoteConfigProvider() ?: return
        try {
            rc.fetchAndActivate().addOnCompleteListener { task ->
                if (task.isSuccessful) {
                    publishSnapshot(rc)
                } else {
                    task.exception?.let { err ->
                        AppLogger.w("RemoteConfig", "Remote Config fetchAndActivate failed; retaining cached/defaults", err)
                    }
                }
            }
        } catch (e: Exception) {
            AppLogger.w("RemoteConfig", "Remote Config refreshAsync threw exception", e)
        }
    }

    private fun publishSnapshot(rc: FirebaseRemoteConfig) {
        val defaults = AppRuntimeConfig()
        val updated = AppRuntimeConfig(
            newContactExtractor = rc.getBoolean("flag_new_contact_extractor"),
            newAddressExtractor = rc.getBoolean("flag_new_address_extractor"),
            sharedDecode = rc.getBoolean("flag_shared_decode"),
            instantExtraction = rc.getBoolean("flag_instant_extraction"),
            reextractOnOpen = rc.getBoolean("flag_reextract_on_open"),
            workerHardening = rc.getBoolean("flag_worker_hardening"),
            maxDecodePixels = rc.getLong("max_decode_pixels").toInt()
                .takeIf { it in 1_000_000..16_000_000 } ?: defaults.maxDecodePixels,
            cloudAiModelName = rc.getString("cloud_ai_model_name").trim()
                .ifBlank { defaults.cloudAiModelName },
            cloudAiEmbeddingModel = rc.getString("cloud_ai_embedding_model").trim()
                .ifBlank { defaults.cloudAiEmbeddingModel },
            geminiMinIntervalMs = rc.getLong("gemini_min_interval_ms")
                .takeIf { it in 1_000L..60_000L } ?: defaults.geminiMinIntervalMs,
            workerBatchLimit = rc.getLong("worker_batch_limit").toInt()
                .takeIf { it in 1..10 } ?: defaults.workerBatchLimit,
            workerMaxItemsPerRun = rc.getLong("worker_max_items_per_run").toInt()
                .takeIf { it in 4..100 } ?: defaults.workerMaxItemsPerRun,
            earlyAccessUnlimited = rc.getBoolean("early_access_unlimited"),
            freeAiScansQuota = rc.getLong("free_ai_scans_quota").toInt()
                .takeIf { it in 1..10_000 } ?: defaults.freeAiScansQuota
        )
        _configFlow.value = updated
        RuntimeConfigHolder.applyToStaticFlags(updated)
    }
}
