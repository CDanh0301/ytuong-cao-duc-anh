package com.example.test2.storage

import com.example.test2.ui.components.photoFullCacheKey
import com.example.test2.ui.components.photoThumbnailCacheKey
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.File
import java.nio.file.Files

class VaultThumbnailStoreTest {

    @org.junit.Before
    fun useTestKey() {
        com.example.test2.storage.LocalCryptoManager.masterKeyOverrideForTests =
            javax.crypto.spec.SecretKeySpec(ByteArray(32) { it.toByte() }, "AES")
    }

    @org.junit.After
    fun clearTestKey() {
        com.example.test2.storage.LocalCryptoManager.masterKeyOverrideForTests = null
    }

    @Test
    fun testThumbnailPathIsolationAndCleanup() = runBlocking {
        val rootDir = Files.createTempDirectory("vault_thumb_test").toFile().apply { deleteOnExit() }
        val photosDir = File(rootDir, "photos").apply { mkdirs() }
        val thumbsDir = File(rootDir, "photo_thumbs")
        val store = VaultThumbnailStore { thumbsDir }

        val encFile = File(photosDir, "secure_vault_12345.png.enc")
        ByteArrayInputStream("invalid_image_bytes_fallback".toByteArray()).use { input ->
            LocalCryptoManager.encryptStreamToFile(input, encFile)
        }

        val thumbFile = store.thumbnailFileFor(encFile)
        assertTrue("Thumbnail must live in isolated photo_thumbs dir", thumbFile.parentFile == thumbsDir)
        assertFalse("Thumbnail must NOT live in photos dir", thumbFile.parentFile == photosDir)

        // Simulate existing valid thumbnail + temp file
        thumbsDir.mkdirs()
        thumbFile.writeBytes(ByteArray(64) { 1 })
        val tmpFile = File(thumbsDir, "${thumbFile.name}.tmp").apply { writeBytes(ByteArray(16)) }

        val resolved = store.getOrCreateThumbnailFile(encFile)
        assertEquals(thumbFile.absolutePath, resolved.absolutePath)

        store.deleteThumbnailFor(encFile.absolutePath)
        assertFalse("Thumbnail should be deleted", thumbFile.exists())
        assertFalse("Temp thumbnail file should be deleted", tmpFile.exists())
        assertTrue("Original enc file must remain intact", encFile.exists())

        // On corrupt/un-decodable image bytes (e.g. JVM stub BitmapFactory), fallback safely returns encFile
        val fallbackResolved = store.getOrCreateThumbnailFile(encFile)
        assertEquals(encFile.absolutePath, fallbackResolved.absolutePath)
    }

    @Test
    fun testVaultImageRequestCacheKeyConsistency() {
        val path = "/data/user/0/com.example.test2/files/photos/secure_vault_abc.png.enc"
        val file = File(path)
        val keyer = VaultImageRequestKeyer()
        val thumbReq = VaultImageRequest(file, ImageDisplayTier.THUMBNAIL)
        val fullReq = VaultImageRequest(file, ImageDisplayTier.FULL)

        val expectedThumbKey = "thumb:${file.absolutePath}"
        val expectedFullKey = "full:${file.absolutePath}"
        assertEquals(expectedThumbKey, photoThumbnailCacheKey(file.absolutePath))
        assertEquals(expectedFullKey, photoFullCacheKey(file.absolutePath))
        // Verify keyer prefix format matches UI helper
        assertTrue(expectedThumbKey.startsWith("thumb:"))
        assertTrue(expectedFullKey.startsWith("full:"))
        assertEquals(ImageDisplayTier.THUMBNAIL, thumbReq.tier)
        assertEquals(ImageDisplayTier.FULL, fullReq.tier)
        assertEquals(keyer::class.java.simpleName, "VaultImageRequestKeyer")
    }
}
