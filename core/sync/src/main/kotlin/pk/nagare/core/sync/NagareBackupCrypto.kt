package pk.nagare.core.sync

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.GeneralSecurityException
import java.security.MessageDigest
import java.security.SecureRandom
import java.text.Normalizer
import java.util.Base64
import java.util.Locale
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

@Serializable
data class NagareEnvelopeHeader(
    val magic: String = NagareBackupCrypto.FORMAT_MAGIC,
    val version: Int = NagareBackupCrypto.FORMAT_VERSION,
    val kdf: String = NagareBackupCrypto.KDF_ALGORITHM,
    val iterations: Int = NagareBackupCrypto.DEFAULT_KDF_ITERATIONS,
    val kdfSaltB64: String,
    val snapshotSaltB64: String,
    val nonceB64: String,
    val schemaVersion: Int = 1,
    val createdAtEpochMs: Long,
)

class DerivedMasterKey(
    masterKey: ByteArray,
    kdfSalt: ByteArray,
    val iterations: Int,
) {
    private val _masterKey: ByteArray = masterKey.copyOf()
    private val _kdfSalt: ByteArray = kdfSalt.copyOf()

    val masterKey: ByteArray get() = _masterKey.copyOf()
    val kdfSalt: ByteArray get() = _kdfSalt.copyOf()

    init {
        require(_masterKey.size == NagareBackupCrypto.MASTER_KEY_BYTES) {
            "Master key must be ${NagareBackupCrypto.MASTER_KEY_BYTES} bytes"
        }
        require(_kdfSalt.size == NagareBackupCrypto.KDF_SALT_BYTES) {
            "KDF salt must be ${NagareBackupCrypto.KDF_SALT_BYTES} bytes"
        }
        require(iterations in NagareBackupCrypto.MIN_KDF_ITERATIONS..NagareBackupCrypto.MAX_KDF_ITERATIONS) {
            "KDF iterations out of safe bounds: $iterations"
        }
    }

    fun wipe() {
        _masterKey.fill(0)
        _kdfSalt.fill(0)
    }
}

data class EncryptedBackupEnvelope(
    val envelopeBytes: ByteArray,
    val ciphertextSha256Hex: String,
    val header: NagareEnvelopeHeader,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is EncryptedBackupEnvelope) return false
        return envelopeBytes.contentEquals(other.envelopeBytes) &&
            ciphertextSha256Hex == other.ciphertextSha256Hex &&
            header == other.header
    }

    override fun hashCode(): Int {
        var result = envelopeBytes.contentHashCode()
        result = 31 * result + ciphertextSha256Hex.hashCode()
        result = 31 * result + header.hashCode()
        return result
    }
}

data class ParsedEnvelopeHeader(
    val header: NagareEnvelopeHeader,
    val headerTotalBytes: Int,
    val kdfSalt: ByteArray,
    val snapshotSalt: ByteArray,
    val nonce: ByteArray,
)

sealed class NagareCryptoException(message: String, cause: Throwable? = null) : Exception(message, cause) {
    class InvalidEnvelope(message: String, cause: Throwable? = null) : NagareCryptoException(message, cause)
    class DecryptionFailed(message: String, cause: Throwable? = null) : NagareCryptoException(message, cause)
    class SizeLimitExceeded(message: String) : NagareCryptoException(message)
    class InvalidRecoveryKey(message: String) : NagareCryptoException(message)
}

/**
 * Pure-JVM zero-knowledge encryption for Nagare cloud backups (`nagare_enc_v1`).
 *
 * Wire format:
 *   `[4-byte big-endian headerLen (1..8192)][UTF-8 JSON NagareEnvelopeHeader][AES-256-GCM ciphertext + 16-byte tag]`
 *
 * Security invariants:
 * - Plaintext JSON is GZIP-compressed BEFORE encryption (enforcing <= 25 MiB uncompressed).
 * - Master key is derived via PBKDF2-HMAC-SHA256 (default 600,000 iterations, 32-byte salt, NFC UTF-8).
 * - Each backup derives a fresh 256-bit DEK via HKDF-SHA256(masterKey, random32ByteSnapshotSalt, "nagare_enc_v1_dek")
 *   and encrypts with a fresh 12-byte SecureRandom GCM nonce.
 * - `[4-byte headerLen][headerBytes]` is authenticated as AES-GCM AAD to prevent parameter/header tampering.
 * - On restore, AES-GCM authentication MUST succeed BEFORE GZIP decompression runs (with a 25 MiB cap).
 */
object NagareBackupCrypto {
    const val FORMAT_MAGIC = "nagare_enc_v1"
    const val FORMAT_VERSION = 1
    const val KDF_ALGORITHM = "PBKDF2WithHmacSHA256"
    const val DEFAULT_KDF_ITERATIONS = 600_000
    const val MIN_KDF_ITERATIONS = 100_000
    const val MAX_KDF_ITERATIONS = 2_000_000

    const val MIN_HEADER_BYTES = 1
    const val MAX_HEADER_BYTES = 8_192
    const val KDF_SALT_BYTES = 32
    const val SNAPSHOT_SALT_BYTES = 32
    const val MASTER_KEY_BYTES = 32
    const val GCM_NONCE_BYTES = 12
    const val GCM_TAG_BYTES = 16
    const val GCM_TAG_BITS = 128

    const val MAX_UNCOMPRESSED_BYTES = 25 * 1024 * 1024 // 25 MiB
    const val MAX_ENVELOPE_BYTES = 10 * 1024 * 1024 // 10 MiB (matches Cloudflare Worker cap)

    const val MIN_NEW_PASSPHRASE_LENGTH = 8

    private val HKDF_INFO_DEK = "nagare_enc_v1_dek".toByteArray(Charsets.UTF_8)
    private val HKDF_INFO_DEDUP = "nagare_enc_v1_dedup".toByteArray(Charsets.UTF_8)
    private val BASE32_ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"

    private val secureRandom = SecureRandom()
    private val headerJson = Json {
        prettyPrint = false
        encodeDefaults = true
        ignoreUnknownKeys = false
    }

    fun generateSalt(sizeBytes: Int = KDF_SALT_BYTES): ByteArray {
        require(sizeBytes > 0)
        return ByteArray(sizeBytes).also { secureRandom.nextBytes(it) }
    }

    fun deriveMasterKey(
        passphrase: String,
        kdfSalt: ByteArray = generateSalt(KDF_SALT_BYTES),
        iterations: Int = DEFAULT_KDF_ITERATIONS,
        enforceMinLength: Boolean = false,
    ): DerivedMasterKey {
        val normalized = Normalizer.normalize(passphrase, Normalizer.Form.NFC)
        require(normalized.isNotEmpty()) { "Passphrase cannot be empty" }
        if (enforceMinLength) {
            require(normalized.length >= MIN_NEW_PASSPHRASE_LENGTH) {
                "Passphrase must be at least $MIN_NEW_PASSPHRASE_LENGTH characters"
            }
        }
        require(kdfSalt.size == KDF_SALT_BYTES) { "KDF salt must be $KDF_SALT_BYTES bytes" }
        require(iterations in MIN_KDF_ITERATIONS..MAX_KDF_ITERATIONS) {
            "KDF iterations must be between $MIN_KDF_ITERATIONS and $MAX_KDF_ITERATIONS"
        }

        val chars = normalized.toCharArray()
        val spec = PBEKeySpec(chars, kdfSalt, iterations, MASTER_KEY_BYTES * 8)
        return try {
            val skf = SecretKeyFactory.getInstance(KDF_ALGORITHM)
            val keyBytes = skf.generateSecret(spec).encoded
            try {
                DerivedMasterKey(masterKey = keyBytes, kdfSalt = kdfSalt, iterations = iterations)
            } finally {
                keyBytes.fill(0)
            }
        } finally {
            spec.clearPassword()
            chars.fill('\u0000')
        }
    }

    /**
     * Zero-knowledge deterministic content fingerprint keyed from the user's master key.
     * Allows skipping unchanged backups without leaking a plaintext SHA-256 to the server.
     */
    fun computeContentHmacHex(
        masterKey: ByteArray,
        canonicalPlaintextJsonUtf8: ByteArray,
        kdfSalt: ByteArray,
    ): String {
        require(masterKey.size == MASTER_KEY_BYTES) { "Invalid master key length" }
        require(kdfSalt.size == KDF_SALT_BYTES) { "Invalid KDF salt length" }
        val dedupKey = hkdfSha256(masterKey, kdfSalt, HKDF_INFO_DEDUP, 32)
        return try {
            val mac = Mac.getInstance("HmacSHA256")
            mac.init(SecretKeySpec(dedupKey, "HmacSHA256"))
            bytesToHex(mac.doFinal(canonicalPlaintextJsonUtf8))
        } finally {
            dedupKey.fill(0)
        }
    }

    /**
     * Compresses compact JSON with GZIP first, then encrypts with AES-256-GCM into a
     * self-describing `nagare_enc_v1` envelope <= 10 MiB.
     */
    fun encryptSnapshot(
        plaintextJsonUtf8: ByteArray,
        keyMaterial: DerivedMasterKey,
        schemaVersion: Int = 1,
        createdAtEpochMs: Long = System.currentTimeMillis(),
    ): EncryptedBackupEnvelope {
        if (plaintextJsonUtf8.isEmpty()) {
            throw NagareCryptoException.InvalidEnvelope("Plaintext snapshot cannot be empty")
        }
        if (plaintextJsonUtf8.size > MAX_UNCOMPRESSED_BYTES) {
            throw NagareCryptoException.SizeLimitExceeded(
                "Snapshot exceeds $MAX_UNCOMPRESSED_BYTES byte uncompressed limit",
            )
        }
        require(schemaVersion >= 1) { "schemaVersion must be >= 1" }

        val compressed = gzipCompress(plaintextJsonUtf8)
        val snapshotSalt = generateSalt(SNAPSHOT_SALT_BYTES)
        val nonce = generateSalt(GCM_NONCE_BYTES)
        val kdfSalt = keyMaterial.kdfSalt
        val masterKey = keyMaterial.masterKey

        return try {
            val header = NagareEnvelopeHeader(
                magic = FORMAT_MAGIC,
                version = FORMAT_VERSION,
                kdf = KDF_ALGORITHM,
                iterations = keyMaterial.iterations,
                kdfSaltB64 = encodeB64(kdfSalt),
                snapshotSaltB64 = encodeB64(snapshotSalt),
                nonceB64 = encodeB64(nonce),
                schemaVersion = schemaVersion,
                createdAtEpochMs = createdAtEpochMs,
            )
            val headerBytes = headerJson.encodeToString(header).toByteArray(Charsets.UTF_8)
            if (headerBytes.size !in MIN_HEADER_BYTES..MAX_HEADER_BYTES) {
                throw NagareCryptoException.InvalidEnvelope("Header size out of bounds: ${headerBytes.size}")
            }

            val headerLenBytes = ByteBuffer.allocate(4)
                .order(ByteOrder.BIG_ENDIAN)
                .putInt(headerBytes.size)
                .array()

            val aad = ByteArray(4 + headerBytes.size)
            System.arraycopy(headerLenBytes, 0, aad, 0, 4)
            System.arraycopy(headerBytes, 0, aad, 4, headerBytes.size)

            val dek = hkdfSha256(masterKey, snapshotSalt, HKDF_INFO_DEK, 32)
            val ciphertext = try {
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(dek, "AES"), GCMParameterSpec(GCM_TAG_BITS, nonce))
                cipher.updateAAD(aad)
                cipher.doFinal(compressed)
            } finally {
                dek.fill(0)
            }

            val envelope = ByteArray(aad.size + ciphertext.size)
            System.arraycopy(aad, 0, envelope, 0, aad.size)
            System.arraycopy(ciphertext, 0, envelope, aad.size, ciphertext.size)

            if (envelope.size > MAX_ENVELOPE_BYTES) {
                throw NagareCryptoException.SizeLimitExceeded(
                    "Encrypted backup (${envelope.size} bytes) exceeds 10 MiB cloud envelope cap",
                )
            }

            EncryptedBackupEnvelope(
                envelopeBytes = envelope,
                ciphertextSha256Hex = sha256Hex(envelope),
                header = header,
            )
        } finally {
            masterKey.fill(0)
            compressed.fill(0)
        }
    }

    fun parseHeader(envelopeBytes: ByteArray): ParsedEnvelopeHeader {
        if (envelopeBytes.size < 4 + MIN_HEADER_BYTES + GCM_TAG_BYTES) {
            throw NagareCryptoException.InvalidEnvelope("Envelope is truncated")
        }
        if (envelopeBytes.size > MAX_ENVELOPE_BYTES) {
            throw NagareCryptoException.SizeLimitExceeded("Envelope exceeds 10 MiB hard cap")
        }

        val headerLen = ByteBuffer.wrap(envelopeBytes, 0, 4).order(ByteOrder.BIG_ENDIAN).int
        if (headerLen !in MIN_HEADER_BYTES..MAX_HEADER_BYTES) {
            throw NagareCryptoException.InvalidEnvelope("Invalid envelope header length: $headerLen")
        }
        val headerTotal = 4 + headerLen
        if (envelopeBytes.size < headerTotal + GCM_TAG_BYTES) {
            throw NagareCryptoException.InvalidEnvelope("Envelope ciphertext is truncated")
        }

        val headerStr = String(envelopeBytes, 4, headerLen, Charsets.UTF_8)
        val header = try {
            headerJson.decodeFromString<NagareEnvelopeHeader>(headerStr)
        } catch (e: Exception) {
            throw NagareCryptoException.InvalidEnvelope("Malformed envelope header JSON", e)
        }

        if (header.magic != FORMAT_MAGIC) {
            throw NagareCryptoException.InvalidEnvelope("Unsupported backup magic: ${header.magic}")
        }
        if (header.version != FORMAT_VERSION) {
            throw NagareCryptoException.InvalidEnvelope("Unsupported envelope version: ${header.version}")
        }
        if (header.kdf != KDF_ALGORITHM) {
            throw NagareCryptoException.InvalidEnvelope("Unsupported KDF algorithm: ${header.kdf}")
        }
        if (header.iterations !in MIN_KDF_ITERATIONS..MAX_KDF_ITERATIONS) {
            throw NagareCryptoException.InvalidEnvelope("KDF iterations outside allowed bounds: ${header.iterations}")
        }
        if (header.schemaVersion < 1) {
            throw NagareCryptoException.InvalidEnvelope("Invalid schemaVersion: ${header.schemaVersion}")
        }

        val kdfSalt = decodeB64Fixed(header.kdfSaltB64, KDF_SALT_BYTES, "kdfSalt")
        val snapshotSalt = decodeB64Fixed(header.snapshotSaltB64, SNAPSHOT_SALT_BYTES, "snapshotSalt")
        val nonce = decodeB64Fixed(header.nonceB64, GCM_NONCE_BYTES, "nonce")

        return ParsedEnvelopeHeader(
            header = header,
            headerTotalBytes = headerTotal,
            kdfSalt = kdfSalt,
            snapshotSalt = snapshotSalt,
            nonce = nonce,
        )
    }

    /**
     * Authenticates header AAD + decrypts AES-256-GCM FIRST, then performs bounded GZIP
     * decompression (25 MiB hard cap against zip bombs).
     */
    fun decryptWithMasterKey(envelopeBytes: ByteArray, masterKey: ByteArray): ByteArray {
        require(masterKey.size == MASTER_KEY_BYTES) { "Invalid master key length" }
        val parsed = parseHeader(envelopeBytes)
        val dek = hkdfSha256(masterKey, parsed.snapshotSalt, HKDF_INFO_DEK, 32)
        val compressedPlaintext = try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(dek, "AES"), GCMParameterSpec(GCM_TAG_BITS, parsed.nonce))
            cipher.updateAAD(envelopeBytes, 0, parsed.headerTotalBytes)
            cipher.doFinal(envelopeBytes, parsed.headerTotalBytes, envelopeBytes.size - parsed.headerTotalBytes)
        } catch (e: GeneralSecurityException) {
            throw NagareCryptoException.DecryptionFailed(
                "Decryption failed: wrong passphrase/recovery key or tampered backup",
                e,
            )
        } finally {
            dek.fill(0)
        }

        return try {
            gzipDecompressBounded(compressedPlaintext, MAX_UNCOMPRESSED_BYTES)
        } finally {
            compressedPlaintext.fill(0)
        }
    }

    fun decryptWithPassphrase(envelopeBytes: ByteArray, passphrase: String): ByteArray {
        val parsed = parseHeader(envelopeBytes)
        val derived = deriveMasterKey(
            passphrase = passphrase,
            kdfSalt = parsed.kdfSalt,
            iterations = parsed.header.iterations,
            enforceMinLength = false,
        )
        val mk = derived.masterKey
        return try {
            decryptWithMasterKey(envelopeBytes, mk)
        } finally {
            mk.fill(0)
            derived.wipe()
        }
    }

    fun decryptWithRecoveryKey(envelopeBytes: ByteArray, recoveryKey: String): ByteArray {
        val mk = parseRecoveryKey(recoveryKey)
        return try {
            decryptWithMasterKey(envelopeBytes, mk)
        } finally {
            mk.fill(0)
        }
    }

    /**
     * Formats a 32-byte master key as grouped RFC 4648 Base32 (52 chars = 13 groups of 4)
     * for offline backup/recovery without requiring PBKDF2 derivation.
     */
    fun formatRecoveryKey(masterKey: ByteArray): String {
        require(masterKey.size == MASTER_KEY_BYTES) { "Master key must be $MASTER_KEY_BYTES bytes" }
        val raw = StringBuilder(52)
        var buffer = 0
        var bitsLeft = 0
        for (byte in masterKey) {
            buffer = (buffer shl 8) or (byte.toInt() and 0xFF)
            bitsLeft += 8
            while (bitsLeft >= 5) {
                bitsLeft -= 5
                raw.append(BASE32_ALPHABET[(buffer ushr bitsLeft) and 0x1F])
            }
        }
        if (bitsLeft > 0) {
            raw.append(BASE32_ALPHABET[(buffer shl (5 - bitsLeft)) and 0x1F])
        }
        return raw.toString().chunked(4).joinToString("-")
    }

    fun parseRecoveryKey(formatted: String): ByteArray {
        val cleaned = formatted
            .filterNot { it.isWhitespace() || it == '-' }
            .uppercase(Locale.ROOT)
        if (cleaned.length != 52) {
            throw NagareCryptoException.InvalidRecoveryKey("Recovery key must be 52 Base32 characters")
        }
        val out = ByteArray(MASTER_KEY_BYTES)
        var outIndex = 0
        var buffer = 0
        var bitsLeft = 0
        for (ch in cleaned) {
            val value = BASE32_ALPHABET.indexOf(ch)
            if (value < 0) {
                throw NagareCryptoException.InvalidRecoveryKey("Recovery key contains invalid character")
            }
            buffer = (buffer shl 5) or value
            bitsLeft += 5
            if (bitsLeft >= 8) {
                bitsLeft -= 8
                if (outIndex >= MASTER_KEY_BYTES) {
                    throw NagareCryptoException.InvalidRecoveryKey("Recovery key overflow")
                }
                out[outIndex++] = ((buffer ushr bitsLeft) and 0xFF).toByte()
            }
        }
        // Remaining 4 trailing bits from 52*5 = 260 bits must be zero
        val trailingMask = (1 shl bitsLeft) - 1
        if (outIndex != MASTER_KEY_BYTES || (buffer and trailingMask) != 0) {
            throw NagareCryptoException.InvalidRecoveryKey("Invalid recovery key padding")
        }
        return out
    }

    fun sha256Hex(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        return bytesToHex(digest)
    }

    /** RFC 5869 HKDF-SHA256 (Extract + Expand). */
    internal fun hkdfSha256(ikm: ByteArray, salt: ByteArray, info: ByteArray, length: Int): ByteArray {
        require(length in 1..(32 * 255))
        val effectiveSalt = if (salt.isEmpty()) ByteArray(32) else salt
        val extractMac = Mac.getInstance("HmacSHA256")
        extractMac.init(SecretKeySpec(effectiveSalt, "HmacSHA256"))
        val prk = extractMac.doFinal(ikm)

        val expandMac = Mac.getInstance("HmacSHA256")
        expandMac.init(SecretKeySpec(prk, "HmacSHA256"))

        val result = ByteArray(length)
        var t = ByteArray(0)
        var offset = 0
        var counter = 1
        try {
            while (offset < length) {
                expandMac.reset()
                expandMac.update(t)
                expandMac.update(info)
                expandMac.update(counter.toByte())
                t = expandMac.doFinal()
                val copyLen = minOf(t.size, length - offset)
                System.arraycopy(t, 0, result, offset, copyLen)
                offset += copyLen
                counter++
            }
        } finally {
            prk.fill(0)
            t.fill(0)
        }
        return result
    }

    private fun gzipCompress(raw: ByteArray): ByteArray {
        val out = ByteArrayOutputStream(maxOf(256, raw.size / 3))
        GZIPOutputStream(out).use { it.write(raw) }
        return out.toByteArray()
    }

    private fun gzipDecompressBounded(compressed: ByteArray, maxBytes: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(16 * 1024)
        var total = 0
        try {
            GZIPInputStream(ByteArrayInputStream(compressed)).use { gzip ->
                while (true) {
                    val n = gzip.read(buf)
                    if (n < 0) break
                    total += n
                    if (total > maxBytes) {
                        throw NagareCryptoException.SizeLimitExceeded(
                            "Decompressed backup exceeds $maxBytes byte safety cap",
                        )
                    }
                    out.write(buf, 0, n)
                }
            }
        } catch (e: NagareCryptoException) {
            throw e
        } catch (e: Exception) {
            throw NagareCryptoException.InvalidEnvelope("Corrupted compressed backup payload", e)
        }
        return out.toByteArray()
    }

    private fun encodeB64(bytes: ByteArray): String = Base64.getEncoder().encodeToString(bytes)

    private fun decodeB64Fixed(b64: String, expectedLen: Int, field: String): ByteArray {
        val decoded = try {
            Base64.getDecoder().decode(b64)
        } catch (e: IllegalArgumentException) {
            throw NagareCryptoException.InvalidEnvelope("Invalid Base64 in $field", e)
        }
        if (decoded.size != expectedLen) {
            throw NagareCryptoException.InvalidEnvelope(
                "$field must be $expectedLen bytes, got ${decoded.size}",
            )
        }
        return decoded
    }

    private fun bytesToHex(bytes: ByteArray): String {
        val hexChars = "0123456789abcdef"
        val out = StringBuilder(bytes.size * 2)
        for (b in bytes) {
            val v = b.toInt() and 0xFF
            out.append(hexChars[v ushr 4])
            out.append(hexChars[v and 0x0F])
        }
        return out.toString()
    }
}
