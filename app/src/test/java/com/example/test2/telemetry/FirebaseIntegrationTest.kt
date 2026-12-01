package com.example.test2.telemetry

import com.example.test2.ai.CloudAiBackendClient
import com.example.test2.ai.cards.QualityFlags
import com.example.test2.config.AppRuntimeConfig
import com.example.test2.config.DefaultRuntimeConfigProvider
import com.example.test2.config.RuntimeConfigHolder
import com.example.test2.config.RuntimeConfigProvider
import com.example.test2.security.AppCheckHolder
import com.example.test2.security.AppCheckTokenProvider
import com.example.test2.security.NoOpAppCheckTokenProvider
import com.example.test2.util.AppLogger
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FirebaseIntegrationTest {

    @After
    fun tearDown() {
        AppLogger.installCrashReporter(NoOpCrashReporter)
        RuntimeConfigHolder.install(DefaultRuntimeConfigProvider)
        AppCheckHolder.install(NoOpAppCheckTokenProvider)
        PerformanceHolder.install(NoOpPerformanceTracker)
        QualityFlags.CLOUD_PRIVACY_GATE = true
    }

    @Test
    fun `default runtime config matches baseline constants and protects privacy gate`() {
        val defaults = DefaultRuntimeConfigProvider.currentConfig()
        assertEquals("gemini-3.5-flash-lite", defaults.cloudAiModelName)
        assertEquals("gemini-embedding-2", defaults.cloudAiEmbeddingModel)
        assertEquals(4_800L, defaults.geminiMinIntervalMs)
        assertEquals(4, defaults.workerBatchLimit)
        assertEquals(20, defaults.workerMaxItemsPerRun)
        assertTrue(defaults.earlyAccessUnlimited)
        assertEquals(50, defaults.freeAiScansQuota)
        assertEquals(4_000_000, defaults.maxDecodePixels)

        val customProvider = object : RuntimeConfigProvider {
            private val flow = MutableStateFlow(
                AppRuntimeConfig(
                    newContactExtractor = false,
                    maxDecodePixels = 2_500_000,
                    cloudAiModelName = "gemini-3.5-flash"
                )
            )
            override val configFlow: StateFlow<AppRuntimeConfig> = flow.asStateFlow()
            override fun currentConfig(): AppRuntimeConfig = flow.value
            override fun refreshAsync() = Unit
        }
        RuntimeConfigHolder.install(customProvider)

        assertFalse(QualityFlags.NEW_CONTACT_EXTRACTOR)
        assertEquals(2_500_000, QualityFlags.maxDecodePixels)
        assertEquals("gemini-3.5-flash", RuntimeConfigHolder.currentConfig().cloudAiModelName)
        assertTrue(QualityFlags.CLOUD_PRIVACY_GATE)
    }

    @Test
    fun `app check token is requested only for proxy URL and skipped for custom endpoint or direct key`() = runBlocking {
        var callCount = 0
        AppCheckHolder.install(object : AppCheckTokenProvider {
            override suspend fun getTokenOrNull(forceRefresh: Boolean): String? {
                callCount++
                return "mock-appcheck-jwt"
            }
        })

        val proxyToken = AppCheckHolder.getTokenForProxy(
            proxyBaseUrl = "https://proxy.example.com/v1",
            customEndpoint = ""
        )
        assertEquals("mock-appcheck-jwt", proxyToken)
        assertEquals(1, callCount)

        val customToken = AppCheckHolder.getTokenForProxy(
            proxyBaseUrl = "https://proxy.example.com/v1",
            customEndpoint = "https://custom.example.com/gen"
        )
        assertNull(customToken)
        assertEquals(1, callCount)

        val directToken = AppCheckHolder.getTokenForProxy(
            proxyBaseUrl = "",
            customEndpoint = ""
        )
        assertNull(directToken)
        assertEquals(1, callCount)
    }

    @Test
    fun `buildProxyRequestHeaders attaches X-Firebase-AppCheck only when token present`() {
        val withToken = CloudAiBackendClient.buildProxyRequestHeaders(
            apiKey = "",
            appCheckToken = "appcheck-123"
        )
        assertEquals("application/json; charset=UTF-8", withToken["Content-Type"])
        assertEquals("appcheck-123", withToken["X-Firebase-AppCheck"])
        assertFalse(withToken.containsKey("x-goog-api-key"))

        val withoutToken = CloudAiBackendClient.buildProxyRequestHeaders(
            apiKey = "user-key",
            appCheckToken = null
        )
        assertEquals("user-key", withoutToken["x-goog-api-key"])
        assertFalse(withoutToken.containsKey("X-Firebase-AppCheck"))
    }

    @Test
    fun `AppLogger forwards errors and throwable warnings to CrashReporter`() {
        val recorded = mutableListOf<Triple<String, String, Throwable?>>()
        AppLogger.installCrashReporter(object : CrashReporter {
            override fun recordNonFatal(tag: String, message: String, throwable: Throwable?) {
                recorded.add(Triple(tag, message, throwable))
            }
            override fun setCustomKey(key: String, value: String) = Unit
            override fun setCollectionEnabled(enabled: Boolean) = Unit
        })

        AppLogger.w("TestTag", "warning without throwable")
        assertTrue(recorded.isEmpty())

        val ex = RuntimeException("boom")
        AppLogger.w("TestTag", "warning with throwable", ex)
        AppLogger.e("ErrTag", "error without throwable")

        assertEquals(2, recorded.size)
        assertEquals("TestTag", recorded[0].first)
        assertEquals(ex, recorded[0].third)
        assertEquals("ErrTag", recorded[1].first)
        assertNull(recorded[1].third)
    }
}
