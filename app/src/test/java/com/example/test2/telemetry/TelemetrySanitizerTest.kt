package com.example.test2.telemetry

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TelemetrySanitizerTest {

    @Test
    fun `sanitize removes local file paths content URIs and vault filenames`() {
        val raw = "Failed reading /data/user/0/com.example.test2/files/photos/secure_vault_170000_abc123.jpg.enc and content://media/external/images/media/4512"
        val cleaned = TelemetrySanitizer.sanitize(raw)

        assertFalse(cleaned.contains("/data/user/0"))
        assertFalse(cleaned.contains("secure_vault_"))
        assertFalse(cleaned.contains("4512"))
        assertTrue(cleaned.contains("[REDACTED_PATH]"))
        assertTrue(cleaned.contains("content://[REDACTED_URI]"))
    }

    @Test
    fun `sanitize removes api keys emails and long numeric sequences`() {
        val raw = "Error calling ?key=AIzaSySecret123 for user@example.com with card 4111222233334444 or phone 0912345678"
        val cleaned = TelemetrySanitizer.sanitize(raw)

        assertFalse(cleaned.contains("AIzaSySecret123"))
        assertFalse(cleaned.contains("user@example.com"))
        assertFalse(cleaned.contains("4111222233334444"))
        assertFalse(cleaned.contains("0912345678"))
        assertTrue(cleaned.contains("[REDACTED]"))
        assertTrue(cleaned.contains("[REDACTED_EMAIL]"))
        assertTrue(cleaned.contains("[REDACTED_NUMBER]"))
    }

    @Test
    fun `sanitizeThrowable preserves stacktrace while stripping sensitive message`() {
        val original = IllegalStateException("Decryption failed for /storage/emulated/0/Pictures/CCCD_079123456789.png")
        val sanitized = TelemetrySanitizer.sanitizeThrowable("VaultManager", "decrypt error", original)

        assertFalse(sanitized.message.orEmpty().contains("/storage/emulated/0"))
        assertFalse(sanitized.message.orEmpty().contains("079123456789"))
        assertTrue(sanitized.message.orEmpty().contains("IllegalStateException"))
        assertTrue(sanitized.stackTrace.contentEquals(original.stackTrace))
    }

    @Test
    fun `exception messages never reach telemetry but types and stacks do`() {
        val cause = IllegalArgumentException("Bao cao luong Nguyen Van A.png")
        val original = IllegalStateException("{\"text\":\"tin nhan rieng tu\"}", cause)

        val nonFatal = TelemetrySanitizer.sanitizeThrowable("Tag", "parse failed", original)
        assertFalse(nonFatal.message.orEmpty().contains("tin nhan"))
        assertTrue(nonFatal.message.orEmpty().contains("IllegalStateException"))

        val fatal = TelemetrySanitizer.withoutMessages(original)
        assertFalse(fatal.stackTraceToString().contains("tin nhan"))
        assertFalse(fatal.stackTraceToString().contains("Nguyen Van A"))
        assertTrue(fatal.message.orEmpty().contains("IllegalStateException"))
        assertTrue(fatal.cause?.message.orEmpty().contains("IllegalArgumentException"))
        assertTrue(fatal.stackTrace.contentEquals(original.stackTrace))
    }
}
