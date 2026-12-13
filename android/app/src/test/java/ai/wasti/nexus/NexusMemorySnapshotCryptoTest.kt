package ai.wasti.nexus

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class NexusMemorySnapshotCryptoTest {
    private val passphrase = "correct horse battery staple"
    private val plaintext = """{"schema_version":"1.1","messages":[],"personal_notes":[]}""".toByteArray()

    @Test
    fun encryptedPayloadRoundTripsWithPortableEnvelopeFields() {
        val encrypted = NexusMemorySnapshotCrypto.encrypt(plaintext, passphrase)
        val restored = NexusMemorySnapshotCrypto.decrypt(
            passphrase,
            NexusMemorySnapshotCrypto.KDF,
            NexusMemorySnapshotCrypto.ITERATIONS,
            encrypted.salt,
            encrypted.nonce,
            encrypted.ciphertext
        )
        assertArrayEquals(plaintext, restored)
        assertTrue(encrypted.salt.isNotBlank())
        assertTrue(encrypted.nonce.isNotBlank())
        assertTrue(encrypted.ciphertext.isNotBlank())
    }

    @Test
    fun wrongPassphraseCannotDecryptSnapshot() {
        val encrypted = NexusMemorySnapshotCrypto.encrypt(plaintext, passphrase)
        expectFailure {
            NexusMemorySnapshotCrypto.decrypt(
                "incorrect horse battery staple",
                NexusMemorySnapshotCrypto.KDF,
                NexusMemorySnapshotCrypto.ITERATIONS,
                encrypted.salt,
                encrypted.nonce,
                encrypted.ciphertext
            )
        }
    }

    @Test
    fun ciphertextTamperingIsRejectedByGcmAuthentication() {
        val encrypted = NexusMemorySnapshotCrypto.encrypt(plaintext, passphrase)
        val tampered = (if (encrypted.ciphertext.first() == 'A') "B" else "A") +
            encrypted.ciphertext.drop(1)
        expectFailure {
            NexusMemorySnapshotCrypto.decrypt(
                passphrase,
                NexusMemorySnapshotCrypto.KDF,
                NexusMemorySnapshotCrypto.ITERATIONS,
                encrypted.salt,
                encrypted.nonce,
                tampered
            )
        }
    }

    @Test
    fun unsupportedKdfAndMalformedNonceAreRejectedBeforeDecryption() {
        val encrypted = NexusMemorySnapshotCrypto.encrypt(plaintext, passphrase)
        expectFailure {
            NexusMemorySnapshotCrypto.decrypt(
                passphrase, "PBKDF2-HMAC-SHA1", NexusMemorySnapshotCrypto.ITERATIONS,
                encrypted.salt, encrypted.nonce, encrypted.ciphertext
            )
        }
        expectFailure {
            NexusMemorySnapshotCrypto.decrypt(
                passphrase, NexusMemorySnapshotCrypto.KDF, NexusMemorySnapshotCrypto.ITERATIONS,
                encrypted.salt, "AA", encrypted.ciphertext
            )
        }
    }

    private fun expectFailure(block: () -> Unit) {
        try {
            block()
            fail("Expected the memory snapshot operation to fail.")
        } catch (_: Exception) {
            // Expected: wrong keys, modified ciphertext and invalid parameters must fail closed.
        }
    }
}
