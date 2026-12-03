package com.example.test2.storage

import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import com.example.test2.shared.repository.PersistenceDriver
import com.example.test2.shared.usecases.MediaStoreDeleteResult
import com.example.test2.util.AppLogger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

/**
 * Android encrypted file persistence driver using AES-256-GCM (IDEA.md Part 1).
 */
class AndroidFilePersistenceDriver(private val context: Context) : PersistenceDriver {
    private val encryptedDataFile: File
        get() = File(context.filesDir, "photo_manager_metadata.json.enc")
    private val legacyDataFile: File
        get() = File(context.filesDir, "photo_manager_metadata.json")

    override suspend fun loadData(): String? = withContext(Dispatchers.IO) {
        // 1. Try reading encrypted file
        if (encryptedDataFile.exists()) {
            try {
                val cipherBytes = encryptedDataFile.readBytes()
                val plainBytes = LocalCryptoManager.decrypt(cipherBytes)
                return@withContext String(plainBytes, Charsets.UTF_8)
            } catch (e: Exception) {
                AppLogger.w("AndroidPersistence", "Failed to decrypt metadata file", e)
                // The next save replaces this file: keep a copy so nothing is lost for good.
                try {
                    val backup = File(context.filesDir, "photo_manager_metadata.json.enc.bak")
                    if (!backup.exists()) encryptedDataFile.copyTo(backup)
                } catch (copyError: Exception) {
                    AppLogger.w("AndroidPersistence", "Failed to keep unreadable metadata file", copyError)
                }
            }
        }
        // 2. Fallback to legacy unencrypted file
        if (legacyDataFile.exists()) {
            try {
                return@withContext legacyDataFile.readText()
            } catch (e: Exception) {
                AppLogger.w("AndroidPersistence", "Failed to read legacy metadata file", e)
            }
        }
        null
    }

    override suspend fun saveData(json: String) {
        withContext(Dispatchers.IO) {
            try {
                val plainBytes = json.toByteArray(Charsets.UTF_8)
                val encryptedBytes = LocalCryptoManager.encrypt(plainBytes)
                val tempFile = File(context.filesDir, "photo_manager_metadata.json.enc.tmp")
                tempFile.writeBytes(encryptedBytes)
                tempFile.renameTo(encryptedDataFile)
                // Securely remove unencrypted legacy file if it exists
                if (legacyDataFile.exists()) {
                    legacyDataFile.delete()
                }
            } catch (e: Exception) {
                AppLogger.e("AndroidPersistence", "Failed to save encrypted metadata", e)
            }
        }
    }
}

/**
 * Local Encrypted Photo Storage (IDEA.md Part 1 & Part 3).
 * Encrypts all imported images with AES-256-GCM directly when written to app storage.
 */
class AndroidPhotoStorage(private val context: Context) {
    private val thumbnailStore by lazy { VaultThumbnailStore(context.applicationContext) }
    private val photosDir: File
        get() {
            val dir = File(context.filesDir, "photos")
            if (!dir.exists()) {
                dir.mkdirs()
            }
            return dir
        }

    suspend fun saveImageFromUri(uri: Uri): StoredImageResult? = withContext(Dispatchers.IO) {
        try {
            val contentResolver = context.contentResolver
            val extension = contentResolver.getType(uri)?.substringAfterLast("/") ?: "jpg"
            val uniqueName = "secure_img_${System.currentTimeMillis()}_${UUID.randomUUID().toString().take(6)}.$extension.enc"
            val targetFile = File(photosDir, uniqueName)

            contentResolver.openInputStream(uri)?.use { input ->
                LocalCryptoManager.encryptStreamToFile(input, targetFile)
            } ?: return@withContext null

            try {
                thumbnailStore.generateThumbnailFromEncryptedFile(targetFile)
            } catch (e: Exception) {
                AppLogger.w("AndroidPhotoStorage", "Thumbnail pre-generation skipped", e)
            }

            StoredImageResult(
                fileName = uniqueName,
                filePath = targetFile.absolutePath,
                fileSizeBytes = targetFile.length()
            )
        } catch (e: Exception) {
            AppLogger.e("AndroidPhotoStorage", "Failed to save encrypted image from URI", e)
            null
        }
    }

    suspend fun deletePhysicalFile(filePath: String): Boolean = withContext(Dispatchers.IO) {
        try {
            thumbnailStore.deleteThumbnailFor(filePath)
            val file = File(filePath)
            if (file.exists()) {
                file.delete()
            } else {
                true
            }
        } catch (e: Exception) {
            AppLogger.w("AndroidPhotoStorage", "Failed to delete physical file:", e)
            false
        }
    }

    suspend fun requiresPlatformDeleteConsent(uriStrings: List<String>): Boolean = withContext(Dispatchers.IO) {
        if (uriStrings.isEmpty()) return@withContext false
        uriStrings.any { uriStr ->
            try {
                existsInMediaStore(Uri.parse(uriStr))
            } catch (e: Exception) {
                AppLogger.w("AndroidPhotoStorage", "Failed checking URI existence:", e)
                false
            }
        }
    }

    suspend fun deleteMediaStoreItems(uriStrings: List<String>): MediaStoreDeleteResult = withContext(Dispatchers.IO) {
        if (uriStrings.isEmpty()) return@withContext MediaStoreDeleteResult()

        val missingUris = mutableListOf<String>()
        val consentRequiredUris = mutableListOf<String>()
        val failedUris = mutableListOf<String>()

        for (uriStr in uriStrings.distinct()) {
            try {
                val uri = Uri.parse(uriStr)
                if (!existsInMediaStore(uri)) {
                    missingUris.add(uriStr)
                    continue
                }

                // Scoped storage: the system always asks the user before deleting shared media.
                consentRequiredUris.add(uriStr)
            } catch (e: Exception) {
                AppLogger.w("AndroidPhotoStorage", "Failed deleting MediaStore URI", e)
                failedUris.add(uriStr)
            }
        }

        MediaStoreDeleteResult(
            missingUris = missingUris,
            consentRequiredUris = consentRequiredUris,
            failedUris = failedUris
        )
    }

    private fun existsInMediaStore(uri: Uri): Boolean = try {
        context.contentResolver.query(uri, arrayOf(MediaStore.Images.Media._ID), null, null, null)
            ?.use { it.moveToFirst() } ?: false
    } catch (e: Exception) {
        AppLogger.w("AndroidPhotoStorage", "MediaStore query failed", e)
        false
    }
}

data class StoredImageResult(
    val fileName: String,
    val filePath: String,
    val fileSizeBytes: Long
)
