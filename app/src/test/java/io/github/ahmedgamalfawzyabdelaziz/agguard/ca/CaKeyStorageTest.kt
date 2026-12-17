package io.github.ahmedgamalfawzyabdelaziz.agguard.ca

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Test
import java.security.KeyPairGenerator
import javax.crypto.spec.SecretKeySpec

class CaKeyStorageTest {

    private val wrappingKey = SecretKeySpec(ByteArray(32) { it.toByte() }, "AES")

    @Test
    fun `encrypt decrypt roundtrip preserves the private key`() {
        val keyPair = KeyPairGenerator.getInstance("RSA").apply {
            initialize(2048)
        }.generateKeyPair()
        val encrypted = CaKeyStorage.encryptPrivateKey(keyPair.private, wrappingKey)
        assertFalse(encrypted.contentEquals(keyPair.private.encoded))
        val decrypted = CaKeyStorage.decryptPrivateKey(encrypted, wrappingKey)
        assertArrayEquals(keyPair.private.encoded, decrypted.encoded)
    }

    @Test
    fun `tampered blob is rejected`() {
        val keyPair = KeyPairGenerator.getInstance("RSA").apply {
            initialize(2048)
        }.generateKeyPair()
        val encrypted = CaKeyStorage.encryptPrivateKey(keyPair.private, wrappingKey)
        encrypted[encrypted.size - 1] = (encrypted[encrypted.size - 1] + 1).toByte()
        assertThrows(Exception::class.java) {
            CaKeyStorage.decryptPrivateKey(encrypted, wrappingKey)
        }
    }

    @Test
    fun `wrong wrapping key is rejected`() {
        val keyPair = KeyPairGenerator.getInstance("RSA").apply {
            initialize(2048)
        }.generateKeyPair()
        val encrypted = CaKeyStorage.encryptPrivateKey(keyPair.private, wrappingKey)
        val wrongKey = SecretKeySpec(ByteArray(32) { (it + 1).toByte() }, "AES")
        assertThrows(Exception::class.java) {
            CaKeyStorage.decryptPrivateKey(encrypted, wrongKey)
        }
    }
}
