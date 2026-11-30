package com.example.test2.storage

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import com.example.test2.util.AppLogger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * Manages AES-256-GCM encrypted thumbnails in an isolated [filesDir/photo_thumbs] directory
 * so gallery/search scrolling never decrypts multi-megabyte full-resolution `.enc` files
 * and [com.example.test2.security.VaultManagerImpl.hasRemainingEncryptedFiles] remains exact.
 */
class VaultThumbnailStore internal constructor(
    private val thumbsDirProvider: () -> File
) {
    constructor(context: Context) : this({
        File(context.applicationContext.filesDir, THUMBS_DIR_NAME)
    })

    private val thumbsDir: File
        get() = thumbsDirProvider().apply {
            if (!exists()) {
                mkdirs()
                try {
                    File(this, ".nomedia").createNewFile()
                } catch (_: Exception) {
                }
            }
        }

    fun thumbnailFileFor(encFile: File): File {
        val pathHash = encFile.absolutePath.hashCode().toUInt().toString(16)
        return File(thumbsDir, "${encFile.name}_$pathHash$THUMB_EXTENSION")
    }

    /**
     * Returns an existing valid encrypted thumbnail or lazily generates one on-demand.
     * Falls back to [encFile] if thumbnail generation fails so rendering is never broken.
     */
    suspend fun getOrCreateThumbnailFile(encFile: File): File = withContext(Dispatchers.IO) {
        if (!encFile.exists() || !encFile.isFile || !encFile.isEncryptedFile()) {
            return@withContext encFile
        }
        val thumbFile = thumbnailFileFor(encFile)
        if (isValidThumb(thumbFile, encFile)) {
            return@withContext thumbFile
        }

        val lock = generationLocks.getOrPut(encFile.absolutePath) { Mutex() }
        lock.withLock {
            if (isValidThumb(thumbFile, encFile)) {
                return@withLock thumbFile
            }
            val generated = generateThumbnailFromEncryptedFile(encFile)
            if (generated && thumbFile.exists() && thumbFile.length() > MIN_VALID_THUMB_BYTES) {
                thumbFile
            } else {
                encFile
            }
        }
    }

    /**
     * Decrypts [encFile], downsamples to a compact JPEG thumbnail, and stores it encrypted.
     */
    fun generateThumbnailFromEncryptedFile(encFile: File): Boolean {
        if (!encFile.exists() || !encFile.isFile || encFile.length() == 0L) {
            return false
        }
        return try {
            val plainBytes = LocalCryptoManager.readDecryptedBytes(encFile)
            if (plainBytes.isEmpty()) return false
            generateAndEncryptThumbnailFromBytes(plainBytes, encFile)
        } catch (t: Throwable) {
            AppLogger.w(TAG, "Failed generating encrypted thumbnail for ${encFile.name}", t)
            false
        }
    }

    fun generateAndEncryptThumbnailFromBytes(plainBytes: ByteArray, targetEncFile: File): Boolean {
        if (plainBytes.isEmpty()) return false
        var decoded: Bitmap? = null
        var scaled: Bitmap? = null
        var oriented: Bitmap? = null
        return try {
            val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(plainBytes, 0, plainBytes.size, boundsOpts)
            val origW = boundsOpts.outWidth
            val origH = boundsOpts.outHeight
            if (origW <= 0 || origH <= 0) return false

            var sampleSize = 1
            val largestDim = maxOf(origW, origH)
            while (largestDim / (sampleSize * 2) >= MAX_THUMB_DIMENSION) {
                sampleSize *= 2
            }

            val decodeOpts = BitmapFactory.Options().apply {
                inSampleSize = sampleSize
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            decoded = BitmapFactory.decodeByteArray(plainBytes, 0, plainBytes.size, decodeOpts)
                ?: return false

            val curLargest = maxOf(decoded.width, decoded.height)
            val sizedBitmap = if (curLargest > MAX_THUMB_DIMENSION) {
                val ratio = MAX_THUMB_DIMENSION.toFloat() / curLargest.toFloat()
                val targetW = (decoded.width * ratio).toInt().coerceAtLeast(1)
                val targetH = (decoded.height * ratio).toInt().coerceAtLeast(1)
                scaled = Bitmap.createScaledBitmap(decoded, targetW, targetH, true)
                scaled
            } else {
                decoded
            }

            val finalBitmap = applyExifOrientation(sizedBitmap, plainBytes).also {
                if (it !== sizedBitmap) oriented = it
            }

            val jpegStream = ByteArrayOutputStream(24 * 1024)
            val compressed = finalBitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, jpegStream)
            if (!compressed) return false
            val jpegBytes = jpegStream.toByteArray()
            if (jpegBytes.isEmpty()) return false

            val thumbFile = thumbnailFileFor(targetEncFile)
            val tempFile = File(thumbsDir, "${thumbFile.name}.tmp")
            ByteArrayInputStream(jpegBytes).use { input ->
                LocalCryptoManager.encryptStreamToFile(input, tempFile)
            }
            if (thumbFile.exists()) {
                thumbFile.delete()
            }
            if (!tempFile.renameTo(thumbFile)) {
                tempFile.copyTo(thumbFile, overwrite = true)
                tempFile.delete()
            }
            thumbFile.exists() && thumbFile.length() > MIN_VALID_THUMB_BYTES
        } catch (t: Throwable) {
            AppLogger.w(TAG, "Failed encoding encrypted thumbnail for ${targetEncFile.name}", t)
            false
        } finally {
            oriented?.let { if (!it.isRecycled) it.recycle() }
            scaled?.let { if (!it.isRecycled && it !== oriented) it.recycle() }
            decoded?.let { if (!it.isRecycled && it !== scaled && it !== oriented) it.recycle() }
        }
    }

    fun deleteThumbnailFor(encFilePath: String) {
        if (encFilePath.isBlank() || encFilePath.startsWith("content://")) return
        try {
            val thumbFile = thumbnailFileFor(File(encFilePath))
            if (thumbFile.exists()) {
                thumbFile.delete()
            }
            val tempFile = File(thumbsDir, "${thumbFile.name}.tmp")
            if (tempFile.exists()) {
                tempFile.delete()
            }
        } catch (e: Exception) {
            AppLogger.w(TAG, "Failed deleting thumbnail for $encFilePath", e)
        }
    }

    private fun isValidThumb(thumbFile: File, encFile: File): Boolean {
        return thumbFile.exists() &&
            thumbFile.isFile &&
            thumbFile.length() > MIN_VALID_THUMB_BYTES &&
            thumbFile.lastModified() >= encFile.lastModified()
    }

    private fun applyExifOrientation(bitmap: Bitmap, plainBytes: ByteArray): Bitmap {
        val orientation = try {
            ByteArrayInputStream(plainBytes).use { stream ->
                ExifInterface(stream).getAttributeInt(
                    ExifInterface.TAG_ORIENTATION,
                    ExifInterface.ORIENTATION_NORMAL
                )
            }
        } catch (_: Exception) {
            ExifInterface.ORIENTATION_NORMAL
        }

        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.postScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.postScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> {
                matrix.postRotate(90f)
                matrix.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_TRANSVERSE -> {
                matrix.postRotate(270f)
                matrix.postScale(-1f, 1f)
            }
            else -> return bitmap
        }
        return try {
            Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
        } catch (_: Throwable) {
            bitmap
        }
    }

    companion object {
        private const val TAG = "VaultThumbnailStore"
        private const val THUMBS_DIR_NAME = "photo_thumbs"
        private const val THUMB_EXTENSION = ".thumb"
        private const val MAX_THUMB_DIMENSION = 400
        private const val JPEG_QUALITY = 82
        private const val MIN_VALID_THUMB_BYTES = 32L

        private val generationLocks = ConcurrentHashMap<String, Mutex>()
    }
}
