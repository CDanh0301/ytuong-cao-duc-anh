package com.example.test2.telemetry

/**
 * Sanitizes diagnostic messages before forwarding them to Crashlytics or Performance traces.
 * Guarantees local file paths, content URIs, API keys, and PII tokens never leave the device.
 */
object TelemetrySanitizer {

    private val CONTENT_URI_REGEX = Regex("""content://\S+""", RegexOption.IGNORE_CASE)
    private val FILE_URI_REGEX = Regex("""file://\S+""", RegexOption.IGNORE_CASE)
    private val UNIX_PATH_REGEX = Regex("""/(?:storage|data|sdcard|mnt|var|tmp|Users)/[^\s,;)'"]+""")
    private val WINDOWS_PATH_REGEX = Regex("""[A-Za-z]:\\[^\s,;)'"]+""")
    private val VAULT_FILENAME_REGEX = Regex("""secure_vault_[^\s,;)'"]+""")
    private val EMAIL_REGEX = Regex("""[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}""")
    private val BEARER_OR_KEY_REGEX = Regex(
        """(?i)\b(?:bearer\s+[A-Za-z0-9._\-]+|(?:api[_-]?key|x-goog-api-key|token|secret)\s*[:=]\s*[^\s,;]+)""",
    )
    private val QUERY_KEY_REGEX = Regex("""(?i)([?&](?:key|token|api_key)=)[^&\s]+""")
    private val LONG_DIGIT_SEQ_REGEX = Regex("""\b(?:\d[\s\-]?){8,19}\b""")

    fun sanitize(input: String): String {
        if (input.isBlank()) return ""
        return input
            .replace(QUERY_KEY_REGEX, "$1[REDACTED]")
            .replace(BEARER_OR_KEY_REGEX, "[REDACTED_CREDENTIAL]")
            .replace(CONTENT_URI_REGEX, "content://[REDACTED_URI]")
            .replace(FILE_URI_REGEX, "file://[REDACTED_URI]")
            .replace(UNIX_PATH_REGEX, "[REDACTED_PATH]")
            .replace(WINDOWS_PATH_REGEX, "[REDACTED_PATH]")
            .replace(VAULT_FILENAME_REGEX, "[REDACTED_VAULT_FILE]")
            .replace(EMAIL_REGEX, "[REDACTED_EMAIL]")
            .replace(LONG_DIGIT_SEQ_REGEX, "[REDACTED_NUMBER]")
            .take(512)
    }

    fun sanitizeThrowable(tag: String, message: String, throwable: Throwable?): Throwable {
        val cleanTag = sanitize(tag).ifBlank { "App" }
        val cleanMsg = sanitize(message)
        if (throwable == null) {
            return SanitizedNonFatalException("$cleanTag: $cleanMsg")
        }
        val exName = throwable::class.java.simpleName.ifBlank { "Exception" }
        // Exception messages come from libraries and servers and may quote user content
        // (file names, OCR text, response bodies), so only the type and stack trace are sent.
        val combined = buildString {
            append(cleanTag).append(": ")
            if (cleanMsg.isNotBlank()) append(cleanMsg).append(" | ")
            append(exName)
        }
        return SanitizedNonFatalException(combined).apply {
            stackTrace = throwable.stackTrace
        }
    }

    /** Same crash with the same stack traces (including causes), but without any message text. */
    fun withoutMessages(throwable: Throwable, depth: Int = 0): Throwable {
        val cause = throwable.cause?.takeIf { it !== throwable && depth < 5 }?.let { withoutMessages(it, depth + 1) }
        return SanitizedCrashException(throwable::class.java.name, cause).apply {
            stackTrace = throwable.stackTrace
        }
    }
}

internal class SanitizedNonFatalException(message: String) : RuntimeException(message)

internal class SanitizedCrashException(type: String, cause: Throwable?) : RuntimeException(type, cause)
