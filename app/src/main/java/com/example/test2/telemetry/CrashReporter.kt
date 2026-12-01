package com.example.test2.telemetry

import com.google.firebase.crashlytics.FirebaseCrashlytics

/**
 * Clean Architecture boundary for crash and non-fatal error reporting.
 * Keeps Firebase Crashlytics isolated from domain logic and JVM unit tests.
 */
interface CrashReporter {
    fun recordNonFatal(tag: String, message: String, throwable: Throwable? = null)
    fun setCustomKey(key: String, value: String)
    fun setCollectionEnabled(enabled: Boolean)
}

object NoOpCrashReporter : CrashReporter {
    override fun recordNonFatal(tag: String, message: String, throwable: Throwable?) = Unit
    override fun setCustomKey(key: String, value: String) = Unit
    override fun setCollectionEnabled(enabled: Boolean) = Unit
}

class FirebaseCrashlyticsReporter(
    private val instanceProvider: () -> FirebaseCrashlytics? = {
        try {
            FirebaseCrashlytics.getInstance()
        } catch (_: Throwable) {
            null
        }
    }
) : CrashReporter {

    override fun recordNonFatal(tag: String, message: String, throwable: Throwable?) {
        val crashlytics = instanceProvider() ?: return
        try {
            val cleanTag = TelemetrySanitizer.sanitize(tag)
            val cleanMessage = TelemetrySanitizer.sanitize(message)
            crashlytics.log("$cleanTag: $cleanMessage")
            crashlytics.recordException(TelemetrySanitizer.sanitizeThrowable(cleanTag, cleanMessage, throwable))
        } catch (_: Throwable) {
            // Never allow telemetry failures to affect app execution
        }
    }

    override fun setCustomKey(key: String, value: String) {
        val crashlytics = instanceProvider() ?: return
        try {
            crashlytics.setCustomKey(
                TelemetrySanitizer.sanitize(key),
                TelemetrySanitizer.sanitize(value)
            )
        } catch (_: Throwable) {
        }
    }

    override fun setCollectionEnabled(enabled: Boolean) {
        val crashlytics = instanceProvider() ?: return
        try {
            crashlytics.isCrashlyticsCollectionEnabled = enabled
        } catch (_: Throwable) {
        }
    }
}
