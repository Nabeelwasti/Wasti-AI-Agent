package ai.wasti.nexus

import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

internal data class NexusEncryptedMemoryPayload(
    val salt: String,
    val nonce: String,
    val ciphertext: String
)

/**
 * Portable client-side memory encryption. The envelope format is deliberately compatible
 * with existing PBKDF2-HMAC-SHA256 / AES-256-GCM snapshots (no additional AAD).
 */
internal object NexusMemorySnapshotCrypto {
    const val KDF = "PBKDF2-HMAC-SHA256"
    const val KEY_ID = "pbkdf2-sha256-600k-v1"
    const val ITERATIONS = 600_000
    private const val SALT_BYTES = 16
    private const val NONCE_BYTES = 12
    private const val KEY_BITS = 256
    private const val TAG_BITS = 128

    fun encrypt(plaintext: ByteArray, passphrase: String): NexusEncryptedMemoryPayload {
        require(passphrase.length >= 12) {
            "Choose a memory recovery passphrase with at least 12 characters."
        }
        require(plaintext.isNotEmpty() && plaintext.size <= 700 * 1024) {
            "Memory snapshot payload must be between 1 byte and 700 KB."
        }
        val salt = ByteArray(SALT_BYTES).also(SecureRandom()::nextBytes)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, deriveKey(passphrase, salt))
        val nonce = cipher.iv
        require(nonce.size == NONCE_BYTES) { "The platform generated an invalid AES-GCM nonce." }
        return NexusEncryptedMemoryPayload(
            salt = encode(salt),
            nonce = encode(nonce),
            ciphertext = encode(cipher.doFinal(plaintext))
        )
    }

    fun decrypt(
        passphrase: String,
        kdf: String,
        iterations: Int,
        saltEncoded: String,
        nonceEncoded: String,
        ciphertextEncoded: String
    ): ByteArray {
        require(passphrase.length >= 12) {
            "Enter the same memory recovery passphrase used when saving this snapshot."
        }
        require(kdf == KDF && iterations == ITERATIONS) {
            "Unsupported memory key-derivation settings."
        }
        val salt = decode(saltEncoded)
        val nonce = decode(nonceEncoded)
        val ciphertext = decode(ciphertextEncoded)
        require(salt.size == SALT_BYTES) { "Memory recovery salt is invalid." }
        require(nonce.size == NONCE_BYTES) { "Memory recovery nonce is invalid." }
        require(ciphertext.size in (TAG_BITS / 8 + 1)..(700 * 1024 + TAG_BITS / 8)) {
            "Memory recovery ciphertext has an invalid size."
        }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, deriveKey(passphrase, salt), GCMParameterSpec(TAG_BITS, nonce))
        return cipher.doFinal(ciphertext)
    }

    private fun deriveKey(passphrase: String, salt: ByteArray): SecretKey {
        val characters = passphrase.toCharArray()
        val spec = PBEKeySpec(characters, salt, ITERATIONS, KEY_BITS)
        return try {
            val bytes = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
                .generateSecret(spec).encoded
            SecretKeySpec(bytes, "AES")
        } finally {
            spec.clearPassword()
            characters.fill('\u0000')
        }
    }

    private fun encode(value: ByteArray): String =
        Base64.getUrlEncoder().withoutPadding().encodeToString(value)

    private fun decode(value: String): ByteArray = try {
        Base64.getUrlDecoder().decode(value)
    } catch (error: IllegalArgumentException) {
        throw IllegalArgumentException("Memory snapshot contains invalid base64url data.", error)
    }
}
