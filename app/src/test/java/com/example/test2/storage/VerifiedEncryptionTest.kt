package com.example.test2.storage

import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import javax.crypto.spec.SecretKeySpec
import kotlin.random.Random

class VerifiedEncryptionTest {
    private lateinit var file: File

    @Before
    fun setUp() {
        LocalCryptoManager.masterKeyOverrideForTests = SecretKeySpec(ByteArray(32) { 7 }, "AES")
        file = File.createTempFile("verified", ".enc")
    }

    @After
    fun tearDown() {
        LocalCryptoManager.masterKeyOverrideForTests = null
        LocalCryptoManager.invalidateCachedKey()
        file.delete()
    }

    @Test
    fun `verified encryption round trips content larger than one buffer`() {
        for (size in listOf(1, 65_536, 65_537, 3_000_000)) {
            val bytes = Random(size).nextBytes(size)
            LocalCryptoManager.encryptStreamToFileVerified(ByteArrayInputStream(bytes), file)
            val out = ByteArrayOutputStream()
            val digest = LocalCryptoManager.decryptVerified(file, out)
            assertArrayEquals(bytes, out.toByteArray())
            assertEquals(size.toLong(), digest.size)
            assertTrue(digest.matches(LocalCryptoManager.digestOf(ByteArrayInputStream(bytes))))
            assertArrayEquals(bytes, LocalCryptoManager.readDecryptedBytes(file))
        }
    }

    @Test
    fun `legacy ENC1 files still decrypt verified`() {
        val bytes = Random(1).nextBytes(200_000)
        file.writeBytes(LocalCryptoManager.encrypt(bytes))
        val out = ByteArrayOutputStream()
        LocalCryptoManager.decryptVerified(file, out)
        assertArrayEquals(bytes, out.toByteArray())
    }

    @Test
    fun `damaged or truncated vault file is rejected`() {
        val bytes = Random(2).nextBytes(200_000)
        LocalCryptoManager.encryptStreamToFileVerified(ByteArrayInputStream(bytes), file)
        val good = file.readBytes()

        file.writeBytes(good.copyOf().also { it[it.size / 2] = (it[it.size / 2] + 1).toByte() })
        assertThrows(Exception::class.java) { LocalCryptoManager.decryptVerified(file) }

        file.writeBytes(good.copyOf(good.size - 10))
        assertThrows(Exception::class.java) { LocalCryptoManager.decryptVerified(file) }
    }

    @Test
    fun `empty source and read failure leave no destination file`() {
        assertThrows(IOException::class.java) {
            LocalCryptoManager.encryptStreamToFileVerified(ByteArrayInputStream(ByteArray(0)), file)
        }
        assertFalse(file.exists())

        val failing = object : InputStream() {
            override fun read(): Int = throw IOException("disk")
        }
        assertThrows(IOException::class.java) { LocalCryptoManager.encryptStreamToFileVerified(failing, file) }
        assertFalse(file.exists())
    }

    @Test
    fun `without a keystore nothing is encrypted`() {
        LocalCryptoManager.masterKeyOverrideForTests = null
        LocalCryptoManager.invalidateCachedKey()
        assertThrows(Exception::class.java) { LocalCryptoManager.encrypt(byteArrayOf(1, 2, 3)) }
    }
}
