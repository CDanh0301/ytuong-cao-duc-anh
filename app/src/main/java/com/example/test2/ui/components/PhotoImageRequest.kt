package com.example.test2.ui.components

import android.net.Uri
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import coil.request.ImageRequest
import com.example.test2.shared.models.Photo
import com.example.test2.storage.ImageDisplayTier
import com.example.test2.storage.VaultImageRequest
import com.example.test2.storage.isEncryptedPath
import java.io.File

private const val THUMBNAIL_TARGET_PX = 400

fun photoThumbnailCacheKey(filePath: String): String = "thumb:$filePath"

fun photoFullCacheKey(filePath: String): String = "full:$filePath"

/**
 * Builds a unified Coil [ImageRequest] so all thumbnail surfaces share one MemoryCache entry
 * and full-screen viewers reuse the cached thumbnail immediately as a placeholder.
 */
@Composable
fun rememberPhotoImageRequest(
    photo: Photo,
    tier: ImageDisplayTier
): ImageRequest {
    val context = LocalContext.current
    return remember(photo.filePath, tier, context) {
        val data: Any = when {
            photo.filePath.startsWith("content://") -> Uri.parse(photo.filePath)
            photo.filePath.isEncryptedPath() -> VaultImageRequest(File(photo.filePath), tier)
            else -> File(photo.filePath)
        }

        val thumbKey = photoThumbnailCacheKey(photo.filePath)
        val fullKey = photoFullCacheKey(photo.filePath)

        ImageRequest.Builder(context)
            .data(data)
            .apply {
                if (tier == ImageDisplayTier.THUMBNAIL) {
                    size(THUMBNAIL_TARGET_PX)
                    memoryCacheKey(thumbKey)
                    crossfade(120)
                } else {
                    placeholderMemoryCacheKey(thumbKey)
                    memoryCacheKey(fullKey)
                    crossfade(false)
                }
            }
            .build()
    }
}
