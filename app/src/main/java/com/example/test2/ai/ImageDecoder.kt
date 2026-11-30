package com.example.test2.ai

import android.app.ActivityManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.ExifInterface
import android.net.Uri
import com.example.test2.ai.cards.QualityFlags
import com.example.test2.storage.LocalCryptoManager
import com.example.test2.util.AppLogger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.InputStream
import kotlin.math.roundToInt
import kotlin.math.sqrt

object ImageDecoder {

    data class Decoded(val bitmap: Bitmap, val rotationDegrees: Int)

    suspend fun decode(
        context: Context,
        path: String,
        maxPixels: Int = getEffectiveMaxPixels(context)
    ): Decoded? = withContext(Dispatchers.IO) {
        if (!QualityFlags.SHARED_DECODE) {
            return@withContext legacyDecode(context, path)
        }

        try {
            decodeInternal(context, path, maxPixels)
        } catch (oom: OutOfMemoryError) {
            AppLogger.w("ImageDecoder", "OOM decoding $path with maxPixels=$maxPixels, retrying with half", oom)
            try {
                decodeInternal(context, path, maxPixels / 2)
            } catch (secondOom: OutOfMemoryError) {
                AppLogger.e("ImageDecoder", "Failed to decode $path after OOM retry", secondOom)
                null
            }
        } catch (e: Exception) {
            AppLogger.e("ImageDecoder", "Error decoding image at $path: ${e.message}", e)
            null
        }
    }

    private fun getEffectiveMaxPixels(context: Context): Int {
        return try {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            if (am != null && (am.isLowRamDevice || am.memoryClass < 192)) {
                2_500_000
            } else {
                QualityFlags.maxDecodePixels
            }
        } catch (e: Exception) {
            AppLogger.w("ImageDecoder", "Failed to read memory class", e)
            QualityFlags.maxDecodePixels
        }
    }

    private fun decodeInternal(context: Context, path: String, maxPixels: Int): Decoded? {
        AppLogger.d("ImageDecoder", "decodeInternal starting for $path")
        val sourceFile = File(path)
        if (sourceFile.exists() && LocalCryptoManager.isEncrypted(sourceFile)) {
            return decodeEncryptedInternal(sourceFile, path, maxPixels)
        }

        val rotationDegrees = getRotationDegrees(context, path)

        // 1. Measure dimensions
        val bounds = measureBounds(context, path)
        if (bounds == null) {
            AppLogger.e("ImageDecoder", "measureBounds returned null for $path")
            return null
        }
        val origW = bounds.first
        val origH = bounds.second
        if (origW <= 0 || origH <= 0) {
            AppLogger.e("ImageDecoder", "measureBounds origW/origH invalid ($origW x $origH) for $path")
            return null
        }

        // 2. Compute inSampleSize (power of 2)
        val sampleSize = computeSampleSize(origW, origH, maxPixels)

        // 3. Decode scaled down bitmap
        val options = BitmapFactory.Options().apply {
            inSampleSize = sampleSize
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }

        val decodedBitmap = openStream(context, path)?.use { stream ->
            BitmapFactory.decodeStream(stream, null, options)
        }
        if (decodedBitmap == null) {
            AppLogger.e("ImageDecoder", "decodeStream returned null for $path with sampleSize=$sampleSize")
            return null
        }

        // 4. Fine scale if still above maxPixels
        val finalBitmap = downscaleIfNeeded(decodedBitmap, maxPixels)
        AppLogger.d("ImageDecoder", "decodeInternal SUCCESS for $path: ${finalBitmap.width}x${finalBitmap.height}")
        return Decoded(finalBitmap, rotationDegrees)
    }

    /**
     * Single-pass decryption for encrypted vault files so EXIF, bounds, and bitmap decode
     * never decrypt the file three separate times.
     */
    private fun decodeEncryptedInternal(sourceFile: File, path: String, maxPixels: Int): Decoded? {
        val decryptedBytes = LocalCryptoManager.readDecryptedBytes(sourceFile)
        if (decryptedBytes.isEmpty()) {
            AppLogger.e("ImageDecoder", "Encrypted file decrypted to empty bytes for $path")
            return null
        }

        val rotationDegrees = try {
            java.io.ByteArrayInputStream(decryptedBytes).use { stream ->
                exifOrientationToDegrees(
                    ExifInterface(stream).getAttributeInt(
                        ExifInterface.TAG_ORIENTATION,
                        ExifInterface.ORIENTATION_NORMAL
                    )
                )
            }
        } catch (_: Exception) {
            0
        }

        val boundsOpts = BitmapFactory.Options().apply {
            inJustDecodeBounds = true
        }
        BitmapFactory.decodeByteArray(decryptedBytes, 0, decryptedBytes.size, boundsOpts)
        val origW = boundsOpts.outWidth
        val origH = boundsOpts.outHeight
        if (origW <= 0 || origH <= 0) {
            AppLogger.e("ImageDecoder", "Encrypted measureBounds invalid ($origW x $origH) for $path")
            return null
        }

        val sampleSize = computeSampleSize(origW, origH, maxPixels)
        val decodeOpts = BitmapFactory.Options().apply {
            inSampleSize = sampleSize
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val decodedBitmap = BitmapFactory.decodeByteArray(decryptedBytes, 0, decryptedBytes.size, decodeOpts)
        if (decodedBitmap == null) {
            AppLogger.e("ImageDecoder", "decodeByteArray returned null for $path with sampleSize=$sampleSize")
            return null
        }

        val finalBitmap = downscaleIfNeeded(decodedBitmap, maxPixels)
        AppLogger.d("ImageDecoder", "decodeEncryptedInternal SUCCESS for $path: ${finalBitmap.width}x${finalBitmap.height}")
        return Decoded(finalBitmap, rotationDegrees)
    }

    private fun computeSampleSize(origW: Int, origH: Int, maxPixels: Int): Int {
        var sampleSize = 1
        val curPixels = origW.toLong() * origH.toLong()
        while (curPixels / (sampleSize.toLong() * sampleSize.toLong()) > (maxPixels * 1.35)) {
            sampleSize *= 2
        }
        return sampleSize
    }

    private fun downscaleIfNeeded(decodedBitmap: Bitmap, maxPixels: Int): Bitmap {
        val actualPixels = decodedBitmap.width.toLong() * decodedBitmap.height.toLong()
        return if (actualPixels > (maxPixels * 1.35)) {
            val scale = sqrt(maxPixels.toDouble() / actualPixels.toDouble())
            val targetW = (decodedBitmap.width * scale).roundToInt().coerceAtLeast(1)
            val targetH = (decodedBitmap.height * scale).roundToInt().coerceAtLeast(1)
            val scaled = Bitmap.createScaledBitmap(decodedBitmap, targetW, targetH, true)
            if (scaled != decodedBitmap) {
                decodedBitmap.recycle()
            }
            scaled
        } else {
            decodedBitmap
        }
    }

    private fun exifOrientationToDegrees(orientation: Int): Int {
        return when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> 90
            ExifInterface.ORIENTATION_ROTATE_180 -> 180
            ExifInterface.ORIENTATION_ROTATE_270 -> 270
            else -> 0
        }
    }

    private fun measureBounds(context: Context, path: String): Pair<Int, Int>? {
        val options = BitmapFactory.Options().apply {
            inJustDecodeBounds = true
        }
        val stream = openStream(context, path) ?: return null
        try {
            stream.use {
                BitmapFactory.decodeStream(it, null, options)
            }
        } catch (e: Exception) {
            AppLogger.e("ImageDecoder", "measureBounds exception for $path: ${e.message}", e)
            return null
        }

        if (options.outWidth <= 0 || options.outHeight <= 0) {
            AppLogger.e("ImageDecoder", "measureBounds invalid dimensions (${options.outWidth} x ${options.outHeight}) for $path")
            return null
        }
        return Pair(options.outWidth, options.outHeight)
    }

    private fun getRotationDegrees(context: Context, path: String): Int {
        return try {
            val file = File(path)
            val orientation = if (file.exists() && !LocalCryptoManager.isEncrypted(file)) {
                val exif = ExifInterface(file.absolutePath)
                exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
            } else {
                openStream(context, path)?.use { stream ->
                    val exif = ExifInterface(stream)
                    exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
                } ?: ExifInterface.ORIENTATION_NORMAL
            }

            when (orientation) {
                ExifInterface.ORIENTATION_ROTATE_90 -> 90
                ExifInterface.ORIENTATION_ROTATE_180 -> 180
                ExifInterface.ORIENTATION_ROTATE_270 -> 270
                else -> 0
            }
        } catch (_: Exception) {
            0
        }
    }

    private fun openStream(context: Context, path: String): InputStream? {
        return try {
            val file = File(path)
            if (file.exists() && LocalCryptoManager.isEncrypted(file)) {
                LocalCryptoManager.openDecryptedInputStream(file)
            } else if (path.startsWith("content://")) {
                context.contentResolver.openInputStream(Uri.parse(path))
            } else if (path.startsWith("file://")) {
                context.contentResolver.openInputStream(Uri.parse(path)) ?: file.inputStream()
            } else if (file.exists()) {
                file.inputStream()
            } else {
                context.contentResolver.openInputStream(Uri.fromFile(file))
            }
        } catch (e: Exception) {
            AppLogger.e("ImageDecoder", "openStream failed for $path: ${e.message}", e)
            null
        }
    }

    private fun legacyDecode(context: Context, path: String): Decoded? {
        val stream = openStream(context, path) ?: return null
        val bitmap = stream.use { BitmapFactory.decodeStream(it) } ?: return null
        return Decoded(bitmap, 0)
    }
}
