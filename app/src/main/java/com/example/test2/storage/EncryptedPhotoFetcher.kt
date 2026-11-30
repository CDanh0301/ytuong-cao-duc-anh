package com.example.test2.storage

import android.net.Uri
import coil.ImageLoader
import coil.decode.DataSource
import coil.decode.ImageSource
import coil.fetch.FetchResult
import coil.fetch.Fetcher
import coil.fetch.SourceResult
import coil.key.Keyer
import coil.request.Options
import okio.buffer
import okio.source
import java.io.File

enum class ImageDisplayTier {
    THUMBNAIL,
    FULL
}

data class VaultImageRequest(
    val file: File,
    val tier: ImageDisplayTier
)

class VaultImageRequestKeyer : Keyer<VaultImageRequest> {
    override fun key(data: VaultImageRequest, options: Options): String {
        val prefix = if (data.tier == ImageDisplayTier.THUMBNAIL) "thumb" else "full"
        return "$prefix:${data.file.absolutePath}"
    }
}

/**
 * Custom Coil Fetcher that seamlessly decodes on-device encrypted photos (AES-256-GCM) in memory.
 * For [ImageDisplayTier.THUMBNAIL], resolves and decrypts the compact encrypted thumbnail
 * from [VaultThumbnailStore] instead of the multi-megabyte full-resolution file.
 */
class EncryptedPhotoFetcher(
    private val file: File,
    private val options: Options,
    private val preferThumbnail: Boolean = false,
    private val thumbnailStore: VaultThumbnailStore? = null
) : Fetcher {

    override suspend fun fetch(): FetchResult {
        val targetFile = if (preferThumbnail && thumbnailStore != null) {
            thumbnailStore.getOrCreateThumbnailFile(file)
        } else {
            file
        }
        val decryptedStream = LocalCryptoManager.openDecryptedInputStream(targetFile)
        val bufferedSource = decryptedStream.source().buffer()
        val mimeType = when {
            targetFile.name.endsWith(".thumb", ignoreCase = true) -> "image/jpeg"
            targetFile.name.contains(".png", ignoreCase = true) -> "image/png"
            targetFile.name.contains(".webp", ignoreCase = true) -> "image/webp"
            else -> "image/jpeg"
        }

        return SourceResult(
            source = ImageSource(source = bufferedSource, context = options.context),
            mimeType = mimeType,
            dataSource = DataSource.DISK
        )
    }

    class VaultRequestFactory(
        private val thumbnailStore: VaultThumbnailStore
    ) : Fetcher.Factory<VaultImageRequest> {
        override fun create(data: VaultImageRequest, options: Options, imageLoader: ImageLoader): Fetcher? {
            if (LocalCryptoManager.isEncrypted(data.file)) {
                return EncryptedPhotoFetcher(
                    file = data.file,
                    options = options,
                    preferThumbnail = data.tier == ImageDisplayTier.THUMBNAIL,
                    thumbnailStore = thumbnailStore
                )
            }
            return null
        }
    }

    class FileFactory : Fetcher.Factory<File> {
        override fun create(data: File, options: Options, imageLoader: ImageLoader): Fetcher? {
            if (LocalCryptoManager.isEncrypted(data)) {
                return EncryptedPhotoFetcher(data, options)
            }
            return null
        }
    }

    class StringFactory : Fetcher.Factory<String> {
        override fun create(data: String, options: Options, imageLoader: ImageLoader): Fetcher? {
            val file = File(data)
            if (LocalCryptoManager.isEncrypted(file)) {
                return EncryptedPhotoFetcher(file, options)
            }
            return null
        }
    }

    class UriFactory : Fetcher.Factory<Uri> {
        override fun create(data: Uri, options: Options, imageLoader: ImageLoader): Fetcher? {
            val path = data.path ?: return null
            val file = File(path)
            if (LocalCryptoManager.isEncrypted(file)) {
                return EncryptedPhotoFetcher(file, options)
            }
            return null
        }
    }
}
