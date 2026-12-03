package com.example.test2.security

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import com.example.test2.data.local.prefs.VaultPrefsDataSource
import com.example.test2.storage.LocalCryptoManager
import com.example.test2.storage.VaultThumbnailStore
import com.example.test2.telemetry.PerformanceHolder
import com.example.test2.util.AppLogger
import com.example.test2.util.PhotoAccess
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Process-wide re-entrant eviction guard shared by [VaultManagerImpl] and [PrivacyVaultManager]
 * so MediaStore ContentObservers suppress self-triggered delete notifications cleanly.
 */
internal object VaultEvictionGuard {
    val isInternalEvicting = AtomicBoolean(false)
    private val evictionDepth = AtomicInteger(0)
    val exemptLock = Any()

    fun beginInternalEviction() {
        if (evictionDepth.incrementAndGet() > 0) {
            isInternalEvicting.set(true)
        }
    }

    fun endInternalEviction() {
        val remaining = evictionDepth.updateAndGet { current -> if (current > 0) current - 1 else 0 }
        if (remaining == 0) {
            isInternalEvicting.set(false)
        }
    }
}

/**
 * Process-wide store of vaulted originals still waiting for the user's MediaStore delete
 * confirmation. Shared by every [VaultManagerImpl] instance (UI, workers) and persisted in prefs.
 */
internal object PendingOriginalRemovalStore {
    private val lock = Any()
    @Volatile private var loaded = false
    private val _state = MutableStateFlow<Set<String>>(emptySet())
    val state: StateFlow<Set<String>> = _state.asStateFlow()

    fun ensureLoaded(prefs: VaultPrefsDataSource) {
        if (loaded) return
        synchronized(lock) {
            if (!loaded) {
                _state.value = prefs.getPendingOriginalRemovals()
                loaded = true
            }
        }
    }

    fun update(prefs: VaultPrefsDataSource, transform: (Set<String>) -> Set<String>) {
        synchronized(lock) {
            ensureLoaded(prefs)
            val next = transform(_state.value)
            if (next != _state.value) {
                prefs.savePendingOriginalRemovals(next)
                _state.value = next
            }
        }
    }
}

/**
 * Serializes work on vault files across every [VaultManagerImpl] instance, so the gallery scan and
 * the background worker can never encrypt the same photo at the same time.
 */
internal object VaultFileGuard {
    val mutex = Mutex()

    /** Sources encrypted by this process; their MediaStore ids cannot have been reused meanwhile. */
    val sourcesOfThisProcess: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()
}

/**
 * Default Android implementation of [IVaultManager] encapsulating AES-256-GCM Privacy Vault
 * encryption, eviction, restoration, and exemption rules via [VaultPrefsDataSource].
 */
class VaultManagerImpl(context: Context) : IVaultManager {

    private val appContext = context.applicationContext
    private val prefsSource = VaultPrefsDataSource(appContext)
    private val thumbnailStore by lazy { VaultThumbnailStore(appContext) }

    override val pendingOriginalRemovals: StateFlow<Set<String>>
        get() {
            PendingOriginalRemovalStore.ensureLoaded(prefsSource)
            return PendingOriginalRemovalStore.state
        }

    override fun isOriginalPendingRemoval(uriString: String): Boolean =
        uriString in pendingOriginalRemovals.value

    override fun onOriginalsRemoved(uriStrings: Collection<String>) {
        if (uriStrings.isEmpty()) return
        PendingOriginalRemovalStore.update(prefsSource) { it - uriStrings.toSet() }
    }

    override suspend fun prunePendingOriginalRemovals(): Set<String> = withContext(Dispatchers.IO) {
        val current = pendingOriginalRemovals.value
        if (current.isEmpty()) return@withContext current
        val visible = current.filter { mediaStoreRowExists(Uri.parse(it)) }.toSet()
        // Without full access a missing row may only be hidden from us: keep it queued.
        if (PhotoAccess.current(appContext) == PhotoAccess.FULL && visible.size < current.size) {
            PendingOriginalRemovalStore.update(prefsSource) { it - (current - visible) }
        }
        visible
    }

    private fun mediaStoreRowExists(uri: Uri): Boolean {
        return try {
            appContext.contentResolver.query(
                uri,
                arrayOf(MediaStore.Images.Media._ID),
                null,
                null,
                null
            )?.use { it.moveToFirst() } ?: false
        } catch (e: Exception) {
            AppLogger.w(TAG, "mediaStoreRowExists failed", e)
            // Keep the entry when unsure; the system delete request simply skips missing rows.
            true
        }
    }

    override fun isVaultEnabled(): Boolean = prefsSource.isVaultEnabled()

    override fun setVaultEnabled(enabled: Boolean) {
        prefsSource.setVaultEnabled(enabled)
    }

    override fun getVaultScope(): String = prefsSource.getVaultScope()

    override fun setVaultScope(scope: String) {
        prefsSource.setVaultScope(scope)
    }

    override fun getPendingVaultScope(): String? = prefsSource.getPendingVaultScope()

    override fun setPendingVaultScope(scope: String?) {
        prefsSource.setPendingVaultScope(scope)
    }

    override fun getVaultEnabledSince(): Long = prefsSource.getVaultEnabledSince()

    override fun setVaultEnabledSince(timestamp: Long) {
        prefsSource.setVaultEnabledSince(timestamp)
    }

    override fun shouldVaultScreenshot(dateAddedMillis: Long): Boolean {
        if (!isVaultEnabled()) return false
        if (getVaultScope() == VaultPrefsDataSource.SCOPE_NEW_ONLY) {
            return dateAddedMillis >= getVaultEnabledSince()
        }
        return true
    }

    private fun normalizeExemptKey(idOrMediaId: String): String {
        val trimmed = idOrMediaId.trim()
        return if (trimmed.startsWith("device_")) trimmed else "device_$trimmed"
    }

    override fun markRestoredExempt(photoIdOrMediaId: String) {
        if (photoIdOrMediaId.isBlank()) return
        val key = normalizeExemptKey(photoIdOrMediaId)
        synchronized(VaultEvictionGuard.exemptLock) {
            val current = prefsSource.getRestoredExemptIds().toMutableSet()
            if (current.add(key)) {
                prefsSource.saveRestoredExemptIds(current)
            }
        }
    }

    override fun clearRestoredExempt(photoIdOrMediaId: String) {
        if (photoIdOrMediaId.isBlank()) return
        val key = normalizeExemptKey(photoIdOrMediaId)
        synchronized(VaultEvictionGuard.exemptLock) {
            val current = prefsSource.getRestoredExemptIds().toMutableSet()
            if (current.remove(key)) {
                prefsSource.saveRestoredExemptIds(current)
            }
        }
    }

    override fun isRestoredExempt(photoIdOrMediaId: String): Boolean {
        if (photoIdOrMediaId.isBlank()) return false
        val key = normalizeExemptKey(photoIdOrMediaId)
        synchronized(VaultEvictionGuard.exemptLock) {
            val current = prefsSource.getRestoredExemptIds()
            return current.contains(key) || current.contains(photoIdOrMediaId)
        }
    }

    override fun clearAllRestoredExempts() {
        synchronized(VaultEvictionGuard.exemptLock) {
            prefsSource.clearRestoredExemptIds()
        }
    }

    override fun shouldAutoVaultPhoto(photoId: String, dateAddedMillis: Long): Boolean {
        if (!shouldVaultScreenshot(dateAddedMillis)) return false
        if (isRestoredExempt(photoId)) return false
        return true
    }

    override fun hasPromptedConsent(): Boolean = prefsSource.hasPromptedConsent()

    override fun setPromptedConsent(prompted: Boolean) {
        prefsSource.setPromptedConsent(prompted)
    }

    override fun hasVaultStorageAccess(): Boolean {
        return PhotoAccess.current(appContext) != PhotoAccess.NONE
    }

    override fun shouldOfferMediaManagement(): Boolean {
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !MediaStore.canManageMedia(appContext)
    }

    override fun sanitizeRestoreFileName(
        rawTitle: String,
        encryptedFilePath: String,
        fallbackFileName: String
    ): String = sanitizeRestoreFileNameCore(rawTitle, encryptedFilePath, fallbackFileName)

    override fun beginInternalEviction() {
        VaultEvictionGuard.beginInternalEviction()
    }

    override fun endInternalEviction() {
        VaultEvictionGuard.endInternalEviction()
    }

    override fun isInternalEvicting(): Boolean = VaultEvictionGuard.isInternalEvicting.get()

    override fun hasRemainingEncryptedFiles(): Boolean {
        return File(appContext.filesDir, "photos")
            .listFiles()
            ?.any { it.isFile && it.name.endsWith(".enc") && it.length() > 0L } == true
    }

    override suspend fun vaultAndEvictScreenshot(
        sourceUriString: String?,
        sourcePath: String,
        originalFileName: String
    ): VaultResult? = withContext(Dispatchers.IO) {
        PerformanceHolder.getTracker().traceSuspend("vault_encrypt_file") { trace ->
            val result = VaultFileGuard.mutex.withLock {
                findExistingCopy(sourceUriString)
                    ?: vaultAndEvictScreenshotCore(sourceUriString, sourcePath, originalFileName)
            }
            if (result != null) {
                trace.putAttribute("is_original_evicted", result.isOriginalEvicted.toString())
                trace.putMetric("file_size_kb", result.fileSizeBytes / 1024L)
            } else {
                trace.putAttribute("is_original_evicted", "failed")
            }
            result
        }
    }

    override suspend fun findVaultedCopy(sourceUriString: String): VaultResult? = withContext(Dispatchers.IO) {
        VaultFileGuard.mutex.withLock { findExistingCopy(sourceUriString) }
    }

    private fun photosDir() = File(appContext.filesDir, "photos")

    /** The current encrypted copy of [sourceUriString], only if it still holds the same content. */
    private fun findExistingCopy(sourceUriString: String?): VaultResult? {
        if (sourceUriString == null) return null
        val copies = prefsSource.getVaultedCopies()
        val file = copies[sourceUriString]?.let { File(photosDir(), it) } ?: return null
        val uri = Uri.parse(sourceUriString)
        return try {
            val stillValid = file.isFile && if (mediaStoreRowExists(uri)) {
                val source = appContext.contentResolver.openInputStream(uri)?.use { LocalCryptoManager.digestOf(it) }
                source != null && LocalCryptoManager.decryptVerified(file).matches(source)
            } else {
                sourceUriString in VaultFileGuard.sourcesOfThisProcess
            }
            if (!stillValid) {
                prefsSource.saveVaultedCopies(copies - sourceUriString)
                return null
            }
            val originalExists = mediaStoreRowExists(uri)
            if (originalExists) PendingOriginalRemovalStore.update(prefsSource) { it + sourceUriString }
            VaultResult(file.absolutePath, file.name, file.length(), isOriginalEvicted = !originalExists)
        } catch (e: Exception) {
            AppLogger.w(TAG, "Existing vault copy could not be verified", e)
            null
        }
    }

    private fun rememberCopy(sourceUriString: String, fileName: String) {
        VaultFileGuard.sourcesOfThisProcess.add(sourceUriString)
        val pending = pendingOriginalRemovals.value
        val kept = prefsSource.getVaultedCopies().filter { (source, name) ->
            File(photosDir(), name).exists() &&
                (source in pending || source in VaultFileGuard.sourcesOfThisProcess)
        }
        prefsSource.saveVaultedCopies(kept + (sourceUriString to fileName))
    }

    override suspend fun removeDuplicateCopies(referencedPaths: Set<String>): Int = withContext(Dispatchers.IO) {
        VaultFileGuard.mutex.withLock {
            val files = photosDir().listFiles()?.filter { it.isFile && it.name.endsWith(".enc") }.orEmpty()
            val referencedNames = referencedPaths.mapTo(HashSet()) { it.substringAfterLast('/') } +
                prefsSource.getVaultedCopies().values
            val (referenced, unreferenced) = files.partition { it.name in referencedNames }
            // A young file may belong to a photo whose record is still being written.
            val newestAllowed = System.currentTimeMillis() - DUPLICATE_MIN_AGE_MS
            var removed = 0
            for (candidate in unreferenced) {
                if (candidate.lastModified() > newestAllowed) continue
                try {
                    val digest = LocalCryptoManager.decryptVerified(candidate)
                    val hasTwin = referenced.any {
                        it.length() == candidate.length() && it.exists() &&
                            LocalCryptoManager.decryptVerified(it).matches(digest)
                    } || hasPublicTwin(digest)
                    if (hasTwin && candidate.delete()) {
                        thumbnailStore.deleteThumbnailFor(candidate.absolutePath)
                        removed++
                    }
                } catch (e: Exception) {
                    AppLogger.w(TAG, "Unreferenced vault file kept", e)
                }
            }
            removed
        }
    }

    /** True when a public photo that is not about to be removed has exactly this content. */
    private fun hasPublicTwin(digest: LocalCryptoManager.ContentDigest): Boolean {
        val pending = pendingOriginalRemovals.value
        val collection = MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        appContext.contentResolver.query(
            collection,
            arrayOf(MediaStore.Images.Media._ID),
            "${MediaStore.Images.Media.SIZE} = ?",
            arrayOf(digest.size.toString()),
            null
        )?.use { cursor ->
            while (cursor.moveToNext()) {
                val uri = ContentUris.withAppendedId(collection, cursor.getLong(0))
                if (uri.toString() in pending) continue
                val twin = appContext.contentResolver.openInputStream(uri)?.use { LocalCryptoManager.digestOf(it) }
                if (twin != null && twin.matches(digest)) return true
            }
        }
        return false
    }

    private fun vaultAndEvictScreenshotCore(
        sourceUriString: String?,
        sourcePath: String,
        originalFileName: String
    ): VaultResult? {
        val sourceUri = sourceUriString?.let { Uri.parse(it) }
        return try {
            val usableSpace = appContext.filesDir.usableSpace
            val minimumSafeMargin = 300 * 1024 * 1024L
            if (usableSpace < minimumSafeMargin) {
                return null
            }

            val photosDir = File(appContext.filesDir, "photos")
            if (!photosDir.exists()) {
                photosDir.mkdirs()
            }

            val extension = originalFileName.substringAfterLast(".", "jpg")
            val uniqueName = "secure_vault_${System.currentTimeMillis()}_${UUID.randomUUID().toString().take(6)}.$extension.enc"
            val targetFile = File(photosDir, uniqueName)

            val streamOpened = try {
                if (sourceUri != null) {
                    appContext.contentResolver.openInputStream(sourceUri)?.use { input ->
                        LocalCryptoManager.encryptStreamToFileVerified(input, targetFile)
                        true
                    } ?: false
                } else false
            } catch (e: Exception) {
                AppLogger.w(TAG, "URI stream encryption failed, trying direct path", e)
                false
            }

            val encryptedSuccessfully = if (streamOpened) {
                true
            } else {
                val directFile = File(sourcePath)
                if (directFile.exists() && directFile.canRead()) {
                    FileInputStream(directFile).use { input ->
                        LocalCryptoManager.encryptStreamToFileVerified(input, targetFile)
                    }
                    true
                } else {
                    false
                }
            }

            if (!encryptedSuccessfully || !targetFile.exists() || targetFile.length() == 0L) {
                if (targetFile.exists()) {
                    try {
                        targetFile.delete()
                    } catch (e: Exception) {
                        AppLogger.w(TAG, "Failed to delete incomplete vault file", e)
                    }
                }
                return null
            }

            // Pre-generate encrypted thumbnail so gallery scrolling never decrypts full-res file
            try {
                thumbnailStore.generateThumbnailFromEncryptedFile(targetFile)
            } catch (e: Exception) {
                AppLogger.w(TAG, "Thumbnail pre-generation skipped", e)
            }

            if (sourceUriString != null) rememberCopy(sourceUriString, uniqueName)

            // Best-effort direct removal (succeeds for media this app owns or on legacy storage).
            // Without "All files access", originals owned by SystemUI on Android 11+ are queued
            // instead and removed through one batched MediaStore.createDeleteRequest from the UI.
            var originalEvicted = false
            run {
                beginInternalEviction()
                try {
                    val resolvedPath = resolvePhysicalPath(sourceUri, sourcePath)
                    var deletedRows = 0
                    if (sourceUri != null) {
                        try {
                            deletedRows = appContext.contentResolver.delete(sourceUri, null, null)
                            if (deletedRows > 0) {
                                originalEvicted = true
                            }
                        } catch (e: Exception) {
                            AppLogger.w(TAG, "contentResolver.delete failed", e)
                        }
                    }

                    if (!resolvedPath.isNullOrBlank()) {
                        val originalFile = File(resolvedPath)
                        if (originalFile.exists() && originalFile.delete()) {
                            originalEvicted = true
                        }
                        if (deletedRows <= 0) {
                            try {
                                MediaScannerConnection.scanFile(
                                    appContext,
                                    arrayOf(resolvedPath),
                                    null
                                ) { _, _ -> }
                            } catch (e: Exception) {
                                AppLogger.w(TAG, "MediaScannerConnection.scanFile failed", e)
                            }
                        }
                    }

                    try {
                        appContext.contentResolver.notifyChange(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, null)
                        if (sourceUri != null) {
                            appContext.contentResolver.notifyChange(sourceUri, null)
                        }
                    } catch (e: Exception) {
                        AppLogger.w(TAG, "notifyChange failed during eviction", e)
                    }
                } catch (e: Exception) {
                    AppLogger.w(TAG, "Error during original eviction", e)
                } finally {
                    endInternalEviction()
                }
            }

            if (!originalEvicted &&
                sourceUriString != null &&
                sourceUri != null &&
                mediaStoreRowExists(sourceUri)
            ) {
                PendingOriginalRemovalStore.update(prefsSource) { it + sourceUriString }
            }

            VaultResult(
                newFilePath = targetFile.absolutePath,
                newFileName = uniqueName,
                fileSizeBytes = targetFile.length(),
                isOriginalEvicted = originalEvicted
            )
        } catch (e: Exception) {
            AppLogger.e(TAG, "vaultAndEvictScreenshot failed", e)
            null
        }
    }

    private fun resolvePhysicalPath(sourceUri: Uri?, sourcePath: String): String? {
        if (sourcePath.isNotBlank() && !sourcePath.startsWith("content://")) {
            return sourcePath
        }
        if (sourceUri == null) return null
        return try {
            appContext.contentResolver.query(
                sourceUri,
                arrayOf(MediaStore.Images.Media.DATA),
                null,
                null,
                null
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val col = cursor.getColumnIndex(MediaStore.Images.Media.DATA)
                    if (col >= 0) cursor.getString(col) else null
                } else null
            }
        } catch (e: Exception) {
            AppLogger.w(TAG, "resolvePhysicalPath failed", e)
            null
        }
    }

    override suspend fun restoreAndEvictScreenshot(
        vaultedFilePath: String,
        originalFileName: String,
        originalDateAddedMillis: Long?,
        markExemptOnRestore: Boolean
    ): RestoreResult? = withContext(Dispatchers.IO) {
        PerformanceHolder.getTracker().traceSuspend("vault_restore_file") { trace ->
            val result = VaultFileGuard.mutex.withLock {
                restoreAndEvictScreenshotCore(
                    vaultedFilePath = vaultedFilePath,
                    originalFileName = originalFileName,
                    originalDateAddedMillis = originalDateAddedMillis,
                    markExemptOnRestore = markExemptOnRestore
                )
            }
            if (result != null) {
                trace.putAttribute("outcome", "success")
                trace.putMetric("file_size_kb", result.fileSizeBytes / 1024L)
            } else {
                trace.putAttribute("outcome", "failed")
            }
            result
        }
    }

    private fun restoreAndEvictScreenshotCore(
        vaultedFilePath: String,
        originalFileName: String,
        originalDateAddedMillis: Long?,
        markExemptOnRestore: Boolean
    ): RestoreResult? {
        try {
            val vaultedFile = File(vaultedFilePath)
            val vaultedFileSize = vaultedFile.length()
            if (!vaultedFile.exists() || !vaultedFile.canRead() || vaultedFileSize == 0L) {
                AppLogger.w(TAG, "restoreAndEvictScreenshot missing/empty vaulted file:")
                return null
            }

            val finalCleanName = sanitizeRestoreFileName(
                rawTitle = originalFileName,
                encryptedFilePath = vaultedFilePath,
                fallbackFileName = vaultedFile.name
            )

            val mimeType = when {
                finalCleanName.endsWith(".png", ignoreCase = true) -> "image/png"
                finalCleanName.endsWith(".webp", ignoreCase = true) -> "image/webp"
                else -> "image/jpeg"
            }

            val nowMillis = System.currentTimeMillis()
            val resolvedOriginalMillis = if (originalDateAddedMillis != null && originalDateAddedMillis > 0L) {
                if (originalDateAddedMillis > 10_000_000_000L) originalDateAddedMillis else originalDateAddedMillis * 1000L
            } else {
                nowMillis
            }
            val timestampSec = resolvedOriginalMillis / 1000L

            val contentValues = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, finalCleanName)
                put(MediaStore.Images.Media.MIME_TYPE, mimeType)
                put(MediaStore.Images.Media.DATE_TAKEN, resolvedOriginalMillis)
                put(MediaStore.Images.Media.DATE_ADDED, timestampSec)
                put(MediaStore.Images.Media.DATE_MODIFIED, timestampSec)
                put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/Screenshots")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }

            val contentResolver = appContext.contentResolver
            val insertedUri = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, contentValues)
            if (insertedUri == null) {
                AppLogger.w(TAG, "restoreAndEvictScreenshot MediaStore.insert returned null")
                return null
            }

            val preParsedId = try {
                ContentUris.parseId(insertedUri)
            } catch (_: Exception) {
                -1L
            }
            if (markExemptOnRestore && preParsedId > 0L) {
                markRestoredExempt("device_$preParsedId")
            }

            var writeSuccess = false
            try {
                // The encrypted copy is deleted only after the public file is proven identical to it.
                val expected = contentResolver.openOutputStream(insertedUri)?.use { outputStream ->
                    LocalCryptoManager.decryptVerified(vaultedFile, outputStream)
                }
                val actual = contentResolver.openInputStream(insertedUri)?.use { LocalCryptoManager.digestOf(it) }
                if (expected != null && actual != null && expected.size > 0L && expected.matches(actual)) {
                    val publish = ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }
                    writeSuccess = contentResolver.update(insertedUri, publish, null, null) > 0
                }
            } catch (e: Exception) {
                AppLogger.e(TAG, "restoreAndEvictScreenshot write failed", e)
                writeSuccess = false
            }

            if (!writeSuccess) {
                AppLogger.w(TAG, "restoreAndEvictScreenshot !writeSuccess, deleting pending row")
                if (markExemptOnRestore && preParsedId > 0L) {
                    clearRestoredExempt("device_$preParsedId")
                }
                try {
                    contentResolver.delete(insertedUri, null, null)
                } catch (e: Exception) {
                    AppLogger.w(TAG, "Failed deleting pending MediaStore row", e)
                }
                return null
            }

            var newMediaId = -1L
            var resolvedDataPath = ""
            var resolvedSize = 0L

            try {
                contentResolver.query(
                    insertedUri,
                    arrayOf(
                        MediaStore.Images.Media._ID,
                        MediaStore.Images.Media.SIZE,
                        MediaStore.Images.Media.DATA
                    ),
                    null,
                    null,
                    null
                )?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val idCol = cursor.getColumnIndex(MediaStore.Images.Media._ID)
                        if (idCol >= 0) newMediaId = cursor.getLong(idCol)
                        val sizeCol = cursor.getColumnIndex(MediaStore.Images.Media.SIZE)
                        if (sizeCol >= 0) resolvedSize = cursor.getLong(sizeCol)
                        val dataCol = cursor.getColumnIndex(MediaStore.Images.Media.DATA)
                        if (dataCol >= 0) resolvedDataPath = cursor.getString(dataCol) ?: ""
                    }
                }
            } catch (e: Exception) {
                AppLogger.w(TAG, "Query after restore failed", e)
            }

            if (newMediaId <= 0L) {
                newMediaId = if (preParsedId > 0L) preParsedId else System.currentTimeMillis()
            }
            if (markExemptOnRestore && newMediaId > 0L && newMediaId != preParsedId) {
                markRestoredExempt("device_$newMediaId")
            }

            if (resolvedSize <= 0L && resolvedDataPath.isNotBlank()) {
                val f = File(resolvedDataPath)
                if (f.exists()) resolvedSize = f.length()
            }

            if (resolvedDataPath.isNotBlank()) {
                try {
                    File(resolvedDataPath).setLastModified(resolvedOriginalMillis)
                } catch (e: Exception) {
                    AppLogger.w(TAG, "setLastModified failed", e)
                }
            }
            try {
                val syncTimeValues = ContentValues().apply {
                    put(MediaStore.Images.Media.DATE_TAKEN, resolvedOriginalMillis)
                    put(MediaStore.Images.Media.DATE_MODIFIED, timestampSec)
                }
                contentResolver.update(insertedUri, syncTimeValues, null, null)
            } catch (e: Exception) {
                AppLogger.w(TAG, "Timestamp sync update failed", e)
            }

            try {
                vaultedFile.delete()
            } catch (e: Exception) {
                AppLogger.w(TAG, "Failed deleting vaulted file", e)
            }
            thumbnailStore.deleteThumbnailFor(vaultedFilePath)

            return RestoreResult(
                newUri = insertedUri.toString(),
                newFilePath = insertedUri.toString(),
                newFileName = finalCleanName,
                fileSizeBytes = if (resolvedSize > 0L) resolvedSize else vaultedFileSize,
                newMediaId = newMediaId
            )
        } catch (e: Exception) {
            AppLogger.e(TAG, "restoreAndEvictScreenshot failed", e)
            return null
        }
    }

    companion object {
        private const val TAG = "VaultManagerImpl"
        private const val DUPLICATE_MIN_AGE_MS = 10 * 60 * 1000L

        fun sanitizeRestoreFileNameCore(
            rawTitle: String,
            encryptedFilePath: String,
            fallbackFileName: String
        ): String {
            val strippedEncrypted = encryptedFilePath.substringAfterLast("/").removeSuffix(".enc")
            val resolvedExt = strippedEncrypted
                .substringAfterLast(".", "")
                .lowercase()
                .takeIf { it in setOf("jpg", "jpeg", "png", "webp", "heic", "heif") }
                ?: fallbackFileName.removeSuffix(".enc").substringAfterLast(".", "")
                    .lowercase()
                    .takeIf { it in setOf("jpg", "jpeg", "png", "webp", "heic", "heif") }
                ?: "jpg"

            val baseCandidate = when {
                rawTitle.isNotBlank() && !rawTitle.startsWith("secure_vault_") -> rawTitle
                fallbackFileName.isNotBlank() && !fallbackFileName.startsWith("secure_vault_") ->
                    fallbackFileName.removeSuffix(".enc")
                else -> ""
            }

            val rawBase = baseCandidate
                .replace(Regex("\\.(jpg|jpeg|png|webp|heic|heif)$", RegexOption.IGNORE_CASE), "")
                .replace(Regex("[/\\\\:*?\"<>|\\r\\n\\t]+"), "_")
                .trim(' ', '.', '_')

            val finalBase = if (rawBase.isNotBlank()) {
                rawBase.take(100)
            } else {
                "Screenshot_${System.currentTimeMillis()}"
            }
            return "$finalBase.$resolvedExt"
        }
    }
}
