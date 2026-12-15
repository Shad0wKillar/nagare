package pk.nagare.core.sync

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import java.util.zip.GZIPOutputStream

class NagareBackupCryptoTest {

    // Use minimum safe bound (100k) in unit tests for fast deterministic execution while testing real PBKDF2
    private val testIterations = NagareBackupCrypto.MIN_KDF_ITERATIONS

    @Test
    fun `encrypt and decrypt round-trip succeeds with passphrase and recovery key`() {
        val sampleJson = """{"format":"nagare_backup","schemaVersion":1,"transactions":[{"id":"01A","amountPaisa":125000}]}"""
            .toByteArray(Charsets.UTF_8)
        val derived = NagareBackupCrypto.deriveMasterKey(
            passphrase = "Nagare-PKR-Strong-Passphrase!",
            iterations = testIterations,
            enforceMinLength = true,
        )

        val encrypted = NagareBackupCrypto.encryptSnapshot(
            plaintextJsonUtf8 = sampleJson,
            keyMaterial = derived,
            schemaVersion = 1,
            createdAtEpochMs = 1_797_280_000_000L,
        )

        assertEquals(NagareBackupCrypto.sha256Hex(encrypted.envelopeBytes), encrypted.ciphertextSha256Hex)
        assertEquals(NagareBackupCrypto.FORMAT_MAGIC, encrypted.header.magic)
        assertEquals(NagareBackupCrypto.FORMAT_VERSION, encrypted.header.version)

        // Round-trip via passphrase (simulating a brand-new phone with zero Keystore cache!)
        val decryptedViaPassphrase = NagareBackupCrypto.decryptWithPassphrase(
            encrypted.envelopeBytes,
            "Nagare-PKR-Strong-Passphrase!",
        )
        assertArrayEquals(sampleJson, decryptedViaPassphrase)

        // Round-trip via exported Recovery Key (direct 256-bit master key without PBKDF2)
        val recoveryKey = NagareBackupCrypto.formatRecoveryKey(derived.masterKey)
        assertEquals(13, recoveryKey.split("-").size)
        val decryptedViaRecovery = NagareBackupCrypto.decryptWithRecoveryKey(
            encrypted.envelopeBytes,
            recoveryKey.lowercase().replace("-", " "),
        )
        assertArrayEquals(sampleJson, decryptedViaRecovery)

        derived.wipe()
    }

    @Test
    fun `each encryption uses fresh random nonce and snapshot salt producing distinct ciphertexts`() {
        val payload = """{"format":"nagare_backup","accounts":[{"id":"a1"}]}""".toByteArray(Charsets.UTF_8)
        val derived = NagareBackupCrypto.deriveMasterKey("another-strong-pass", iterations = testIterations)

        val env1 = NagareBackupCrypto.encryptSnapshot(payload, derived, createdAtEpochMs = 1000L)
        val env2 = NagareBackupCrypto.encryptSnapshot(payload, derived, createdAtEpochMs = 1000L)

        assertNotEquals(env1.header.nonceB64, env2.header.nonceB64)
        assertNotEquals(env1.header.snapshotSaltB64, env2.header.snapshotSaltB64)
        assertFalse(env1.envelopeBytes.contentEquals(env2.envelopeBytes))
        assertArrayEquals(payload, NagareBackupCrypto.decryptWithMasterKey(env1.envelopeBytes, derived.masterKey))
        assertArrayEquals(payload, NagareBackupCrypto.decryptWithMasterKey(env2.envelopeBytes, derived.masterKey))
    }

    @Test
    fun `wrong passphrase, tampered ciphertext, and tampered AAD header all fail fast`() {
        val payload = """{"format":"nagare_backup","data":"secret-ledger"}""".toByteArray(Charsets.UTF_8)
        val derived = NagareBackupCrypto.deriveMasterKey("correct-horse-battery", iterations = testIterations)
        val env = NagareBackupCrypto.encryptSnapshot(payload, derived)

        // 1. Wrong passphrase
        try {
            NagareBackupCrypto.decryptWithPassphrase(env.envelopeBytes, "wrong-horse-battery")
            fail("Expected DecryptionFailed for wrong passphrase")
        } catch (_: NagareCryptoException.DecryptionFailed) {
            // expected
        }

        // 2. Tampered ciphertext byte
        val badCipher = env.envelopeBytes.copyOf()
        badCipher[badCipher.lastIndex] = (badCipher[badCipher.lastIndex].toInt() xor 0x01).toByte()
        try {
            NagareBackupCrypto.decryptWithMasterKey(badCipher, derived.masterKey)
            fail("Expected DecryptionFailed for tampered ciphertext")
        } catch (_: NagareCryptoException.DecryptionFailed) {
            // expected
        }

        // 3. Tampered header byte (e.g., flip createdAtEpochMs digit inside JSON header) -> AAD verification fails!
        val badHeader = env.envelopeBytes.copyOf()
        val headerLen = ByteBuffer.wrap(badHeader, 0, 4).order(ByteOrder.BIG_ENDIAN).int
        val headerStr = String(badHeader, 4, headerLen, Charsets.UTF_8)
        val tamperedHeaderStr = headerStr.replace("\"schemaVersion\":1", "\"schemaVersion\":2")
        assertEquals(headerStr.length, tamperedHeaderStr.length)
        System.arraycopy(tamperedHeaderStr.toByteArray(Charsets.UTF_8), 0, badHeader, 4, headerLen)
        try {
            NagareBackupCrypto.decryptWithMasterKey(badHeader, derived.masterKey)
            fail("Expected DecryptionFailed for tampered AAD header")
        } catch (_: NagareCryptoException.DecryptionFailed) {
            // expected
        }
    }

    @Test
    fun `rejects malicious header length and out-of-bounds KDF iterations before running PBKDF2`() {
        // Huge headerLen (> 8192)
        val hugeLen = ByteArray(100)
        ByteBuffer.wrap(hugeLen, 0, 4).order(ByteOrder.BIG_ENDIAN).putInt(999_999)
        try {
            NagareBackupCrypto.parseHeader(hugeLen)
            fail("Expected InvalidEnvelope for oversized headerLen")
        } catch (_: NagareCryptoException.InvalidEnvelope) {
            // expected
        }

        // Out-of-bounds KDF iterations (DoS guard: 50,000,000)
        val fakeHeader = """{"magic":"nagare_enc_v1","version":1,"kdf":"PBKDF2WithHmacSHA256","iterations":50000000,"kdfSaltB64":"${"A".repeat(43)}=","snapshotSaltB64":"${"A".repeat(43)}=","nonceB64":"${"A".repeat(16)}","schemaVersion":1,"createdAtEpochMs":1}"""
            .toByteArray(Charsets.UTF_8)
        val env = ByteArray(4 + fakeHeader.size + 32)
        ByteBuffer.wrap(env, 0, 4).order(ByteOrder.BIG_ENDIAN).putInt(fakeHeader.size)
        System.arraycopy(fakeHeader, 0, env, 4, fakeHeader.size)
        try {
            NagareBackupCrypto.parseHeader(env)
            fail("Expected InvalidEnvelope for excessive iterations")
        } catch (_: NagareCryptoException.InvalidEnvelope) {
            // expected
        }
    }

    @Test
    fun `rejects oversized zip bomb on decrypt even when validly authenticated`() {
        // Build a 26 MiB all-zeros payload -> GZIP shrinks it to ~26 KiB (tiny envelope!),
        // encrypt it validly with AES-GCM, and verify decryptWithMasterKey blocks at 25 MiB!
        val bombPlaintext = ByteArray(NagareBackupCrypto.MAX_UNCOMPRESSED_BYTES + 64 * 1024)
        val compressedBomb = ByteArrayOutputStream().also { out ->
            GZIPOutputStream(out).use { it.write(bombPlaintext) }
        }.toByteArray()
        assertTrue(compressedBomb.size < 100_000)

        val derived = NagareBackupCrypto.deriveMasterKey("zip-bomb-test-pass", iterations = testIterations)
        // Encrypt compressedBomb directly via low-level path to simulate a maliciously crafted valid envelope
        val validSmall = NagareBackupCrypto.encryptSnapshot("ok".toByteArray(), derived)
        // Confirm encryptSnapshot itself also blocks >25 MiB plaintext before upload
        try {
            NagareBackupCrypto.encryptSnapshot(bombPlaintext, derived)
            fail("Expected SizeLimitExceeded on encrypt >25 MiB")
        } catch (_: NagareCryptoException.SizeLimitExceeded) {
            // expected
        }

        // Now forge a validly encrypted envelope wrapping compressedBomb using the same master key
        val parsed = NagareBackupCrypto.parseHeader(validSmall.envelopeBytes)
        val dek = NagareBackupCrypto.hkdfSha256(
            derived.masterKey,
            parsed.snapshotSalt,
            "nagare_enc_v1_dek".toByteArray(),
            32,
        )
        val aad = validSmall.envelopeBytes.copyOfRange(0, parsed.headerTotalBytes)
        val cipher = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(
            javax.crypto.Cipher.ENCRYPT_MODE,
            javax.crypto.spec.SecretKeySpec(dek, "AES"),
            javax.crypto.spec.GCMParameterSpec(128, parsed.nonce),
        )
        cipher.updateAAD(aad)
        val bombCipher = cipher.doFinal(compressedBomb)
        val bombEnv = aad + bombCipher

        try {
            NagareBackupCrypto.decryptWithMasterKey(bombEnv, derived.masterKey)
            fail("Expected SizeLimitExceeded on decompressed zip bomb")
        } catch (_: NagareCryptoException.SizeLimitExceeded) {
            // expected
        }
    }

    @Test
    fun `keyed content HMAC is deterministic for same key and distinct across keys or payloads`() {
        val d1 = NagareBackupCrypto.deriveMasterKey("passphrase-one", iterations = testIterations)
        val d2 = NagareBackupCrypto.deriveMasterKey("passphrase-two", iterations = testIterations)
        val p1 = """{"txns":[1,2,3]}""".toByteArray()
        val p2 = """{"txns":[1,2,4]}""".toByteArray()

        val h1a = NagareBackupCrypto.computeContentHmacHex(d1.masterKey, p1, d1.kdfSalt)
        val h1b = NagareBackupCrypto.computeContentHmacHex(d1.masterKey, p1, d1.kdfSalt)
        val h2 = NagareBackupCrypto.computeContentHmacHex(d2.masterKey, p1, d2.kdfSalt)
        val h3 = NagareBackupCrypto.computeContentHmacHex(d1.masterKey, p2, d1.kdfSalt)

        assertEquals(64, h1a.length)
        assertEquals(h1a, h1b)
        assertNotEquals(h1a, h2)
        assertNotEquals(h1a, h3)
    }

    @Test
    fun `recovery key rejects invalid length, bad chars, and non-zero trailing padding bits`() {
        val mk = NagareBackupCrypto.generateSalt(32)
        val formatted = NagareBackupCrypto.formatRecoveryKey(mk)
        assertArrayEquals(mk, NagareBackupCrypto.parseRecoveryKey(formatted))

        // Corrupt last char so trailing 4 pad bits are non-zero (change 'A' -> 'B' etc.)
        val lastChar = formatted.last()
        val flipped = if (lastChar == 'A') 'B' else 'A'
        val badPad = formatted.dropLast(1) + flipped
        // Flipping LSB of last Base32 char guarantees non-zero trailing pad bit
        val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"
        val origVal = alphabet.indexOf(lastChar)
        val badVal = origVal xor 1
        val definitelyBadPad = formatted.dropLast(1) + alphabet[badVal]
        try {
            NagareBackupCrypto.parseRecoveryKey(definitelyBadPad)
            fail("Expected InvalidRecoveryKey for non-zero trailing padding bits")
        } catch (_: NagareCryptoException.InvalidRecoveryKey) {
            // expected
        }

        try {
            NagareBackupCrypto.parseRecoveryKey("TOO-SHORT")
            fail("Expected InvalidRecoveryKey for short key")
        } catch (_: NagareCryptoException.InvalidRecoveryKey) {
            // expected
        }

        // Invalid Base32 character ('0', '1', '8', '9' are excluded from RFC 4648 Base32)
        try {
            NagareBackupCrypto.parseRecoveryKey("0".repeat(52))
            fail("Expected InvalidRecoveryKey for invalid Base32 char")
        } catch (_: NagareCryptoException.InvalidRecoveryKey) {
            // expected
        }
    }

    @Test
    fun `recovery key parsing is locale-independent under Turkish locale`() {
        val previous = Locale.getDefault()
        try {
            Locale.setDefault(Locale("tr", "TR"))
            // Construct a 32-byte key whose Base32 representation contains 'I'
            val keyWithI = ByteArray(32) { 0x42 }
            val formatted = NagareBackupCrypto.formatRecoveryKey(keyWithI)
            assertTrue("Expected Base32 key to contain 'I': $formatted", formatted.contains('I'))
            val parsed = NagareBackupCrypto.parseRecoveryKey(formatted.lowercase(Locale.ROOT))
            assertArrayEquals(keyWithI, parsed)
        } finally {
            Locale.setDefault(previous)
        }
    }

    @Test
    fun `HKDF-SHA256 matches RFC 5869 Appendix A Test Case 1`() {
        fun hex(s: String): ByteArray = ByteArray(s.length / 2) { i ->
            s.substring(i * 2, i * 2 + 2).toInt(16).toByte()
        }
        val ikm = hex("0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b")
        val salt = hex("000102030405060708090a0b0c")
        val info = hex("f0f1f2f3f4f5f6f7f8f9")
        val expectedOkm = hex(
            "3cb25f25faacd57a90434f64d0362f2a" +
                "2d2d0a90cf1a5a4c5db02d56ecc4c5bf" +
                "34007208d5b887185865",
        )
        val actual = NagareBackupCrypto.hkdfSha256(ikm, salt, info, 42)
        assertArrayEquals(expectedOkm, actual)
    }

    @Test
    fun `PBKDF2 NFC normalization produces identical keys for composed and decomposed Unicode passphrases`() {
        val salt = ByteArray(32) { (it + 1).toByte() }
        val composed = "caf\u00E9-nagare" // é as single codepoint
        val decomposed = "cafe\u0301-nagare" // e + combining acute accent
        val k1 = NagareBackupCrypto.deriveMasterKey(composed, salt, testIterations)
        val k2 = NagareBackupCrypto.deriveMasterKey(decomposed, salt, testIterations)
        assertArrayEquals(k1.masterKey, k2.masterKey)
    }
}
