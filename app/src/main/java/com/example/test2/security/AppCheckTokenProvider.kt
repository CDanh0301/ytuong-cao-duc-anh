package com.example.test2.security

import android.content.Context
import com.example.test2.util.AppLogger
import com.google.firebase.appcheck.FirebaseAppCheck
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

/**
 * Clean Architecture boundary for Firebase App Check token retrieval.
 * Fail-safe: returns null when offline, in JVM unit tests, or before Play Integrity is enabled.
 */
interface AppCheckTokenProvider {
    suspend fun getTokenOrNull(forceRefresh: Boolean = false): String?
}

object NoOpAppCheckTokenProvider : AppCheckTokenProvider {
    override suspend fun getTokenOrNull(forceRefresh: Boolean): String? = null
}

object AppCheckHolder {
    @Volatile
    private var provider: AppCheckTokenProvider = NoOpAppCheckTokenProvider

    fun install(newProvider: AppCheckTokenProvider) {
        provider = newProvider
    }

    /**
     * Fetches an App Check token ONLY when the request targets the configured HTTPS Proxy
     * (never for direct user-supplied API key calls or custom endpoints).
     */
    suspend fun getTokenForProxy(proxyBaseUrl: String, customEndpoint: String): String? {
        if (customEndpoint.isNotBlank() || proxyBaseUrl.isBlank()) {
            return null
        }
        return provider.getTokenOrNull(forceRefresh = false)
    }
}

class FirebaseAppCheckTokenProvider(
    private val appCheckInstanceProvider: () -> FirebaseAppCheck? = {
        try {
            FirebaseAppCheck.getInstance()
        } catch (_: Throwable) {
            null
        }
    }
) : AppCheckTokenProvider {

    fun initialize(context: Context) {
        val appCheck = appCheckInstanceProvider() ?: return
        try {
            appCheck.installAppCheckProviderFactory(AppCheckFactoryProvider.createFactory(context))
        } catch (e: Exception) {
            AppLogger.w("AppCheck", "Failed installing App Check provider factory", e)
        }
    }

    override suspend fun getTokenOrNull(forceRefresh: Boolean): String? {
        val appCheck = appCheckInstanceProvider() ?: return null
        return withTimeoutOrNull(TOKEN_TIMEOUT_MS) {
            suspendCancellableCoroutine { cont ->
                try {
                    appCheck.getAppCheckToken(forceRefresh)
                        .addOnSuccessListener { result ->
                            if (cont.isActive) {
                                cont.resume(result.token.takeIf { it.isNotBlank() })
                            }
                        }
                        .addOnFailureListener { err ->
                            AppLogger.w("AppCheck", "Failed retrieving App Check token; continuing fail-safe", err)
                            if (cont.isActive) {
                                cont.resume(null)
                            }
                        }
                } catch (e: Exception) {
                    AppLogger.w("AppCheck", "App Check token request threw exception", e)
                    if (cont.isActive) {
                        cont.resume(null)
                    }
                }
            }
        }
    }

    companion object {
        private const val TOKEN_TIMEOUT_MS = 3_000L
    }
}
