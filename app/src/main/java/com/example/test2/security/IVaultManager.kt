package com.example.test2.security

import kotlinx.coroutines.flow.StateFlow

data class VaultResult(
    val newFilePath: String,
    val newFileName: String,
    val fileSizeBytes: Long,
    val isOriginalEvicted: Boolean
)

data class RestoreResult(
    val newUri: String,
    val newFilePath: String,
    val newFileName: String,
    val fileSizeBytes: Long,
    val newMediaId: Long
)

/**
 * Pure interface abstracting Privacy Vault encryption, eviction, restoration, and exemption rules
 * without exposing Android UI/Intent/Uri types.
 */
interface IVaultManager {
    fun isVaultEnabled(): Boolean
    fun setVaultEnabled(enabled: Boolean)
    fun getVaultScope(): String
    fun setVaultScope(scope: String)
    fun getPendingVaultScope(): String?
    fun setPendingVaultScope(scope: String?)
    fun getVaultEnabledSince(): Long
    fun setVaultEnabledSince(timestamp: Long)
    fun shouldVaultScreenshot(dateAddedMillis: Long): Boolean
    fun markRestoredExempt(photoIdOrMediaId: String)
    fun clearRestoredExempt(photoIdOrMediaId: String)
    fun isRestoredExempt(photoIdOrMediaId: String): Boolean
    fun clearAllRestoredExempts()
    fun shouldAutoVaultPhoto(photoId: String, dateAddedMillis: Long): Boolean
    fun hasPromptedConsent(): Boolean
    fun setPromptedConsent(prompted: Boolean)
    /** True when the app may read device photos (READ_MEDIA_IMAGES / READ_EXTERNAL_STORAGE). */
    fun hasVaultStorageAccess(): Boolean

    /**
     * True on Android 12+ when the user has not yet granted "Media management", so offering it
     * would let vaulted originals be removed from the gallery without a confirmation each time.
     */
    fun shouldOfferMediaManagement(): Boolean

    /**
     * Content URIs of public originals that are already encrypted in the vault but still need the
     * user's system delete confirmation (Android 11+ scoped storage). Process-wide and persisted.
     */
    val pendingOriginalRemovals: StateFlow<Set<String>>
    fun isOriginalPendingRemoval(uriString: String): Boolean

    /** Forgets [uriStrings] after the system confirmed their deletion. */
    fun onOriginalsRemoved(uriStrings: Collection<String>)

    /** Drops entries whose MediaStore row no longer exists and returns what is still pending. */
    suspend fun prunePendingOriginalRemovals(): Set<String>
    fun sanitizeRestoreFileName(rawTitle: String, encryptedFilePath: String, fallbackFileName: String): String
    fun beginInternalEviction()
    fun endInternalEviction()
    fun isInternalEvicting(): Boolean
    fun hasRemainingEncryptedFiles(): Boolean

    /**
     * Deletes encrypted files that nothing references and whose content is proven identical to a
     * copy that stays available (a referenced vault file or a public photo). Anything else is kept.
     */
    suspend fun removeDuplicateCopies(referencedPaths: Set<String>): Int

    /** The encrypted copy already made from [sourceUriString], or null. Never creates one. */
    suspend fun findVaultedCopy(sourceUriString: String): VaultResult?

    /** Encrypts a photo once: asking again for the same unchanged source returns the existing copy. */
    suspend fun vaultAndEvictScreenshot(
        sourceUriString: String?,
        sourcePath: String,
        originalFileName: String
    ): VaultResult?

    suspend fun restoreAndEvictScreenshot(
        vaultedFilePath: String,
        originalFileName: String,
        originalDateAddedMillis: Long? = null,
        markExemptOnRestore: Boolean = false
    ): RestoreResult?
}
