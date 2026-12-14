package pk.nagare.core.model

import java.security.SecureRandom

interface Clock {
    fun nowEpochMs(): Long
}

object SystemClock : Clock {
    override fun nowEpochMs(): Long = System.currentTimeMillis()
}

interface IdGenerator {
    fun nextId(): String
}

/**
 * Generates canonical 26-character Crockford Base32 ULIDs (48-bit ms timestamp + 80-bit entropy).
 * Lexicographically sortable by creation time and safe as offline-first client IDs.
 */
class UlidGenerator(
    private val clock: Clock = SystemClock,
    private val random: SecureRandom = SecureRandom(),
) : IdGenerator {

    override fun nextId(): String {
        val time = clock.nowEpochMs()
        val chars = CharArray(26)

        // Encode 48-bit timestamp into first 10 Crockford Base32 characters
        var t = time
        for (i in 9 downTo 0) {
            chars[i] = ENCODING[(t and 0x1FL).toInt()]
            t = t ushr 5
        }

        // Encode 80 bits (10 bytes) of cryptographic randomness into last 16 characters
        val bytes = ByteArray(10)
        random.nextBytes(bytes)
        chars[10] = ENCODING[(bytes[0].toInt() and 0xFF) ushr 3]
        chars[11] = ENCODING[((bytes[0].toInt() and 0x07) shl 2) or ((bytes[1].toInt() and 0xFF) ushr 6)]
        chars[12] = ENCODING[(bytes[1].toInt() and 0x3E) ushr 1]
        chars[13] = ENCODING[((bytes[1].toInt() and 0x01) shl 4) or ((bytes[2].toInt() and 0xFF) ushr 4)]
        chars[14] = ENCODING[((bytes[2].toInt() and 0x0F) shl 1) or ((bytes[3].toInt() and 0xFF) ushr 7)]
        chars[15] = ENCODING[(bytes[3].toInt() and 0x7C) ushr 2]
        chars[16] = ENCODING[((bytes[3].toInt() and 0x03) shl 3) or ((bytes[4].toInt() and 0xFF) ushr 5)]
        chars[17] = ENCODING[bytes[4].toInt() and 0x1F]

        chars[18] = ENCODING[(bytes[5].toInt() and 0xFF) ushr 3]
        chars[19] = ENCODING[((bytes[5].toInt() and 0x07) shl 2) or ((bytes[6].toInt() and 0xFF) ushr 6)]
        chars[20] = ENCODING[(bytes[6].toInt() and 0x3E) ushr 1]
        chars[21] = ENCODING[((bytes[6].toInt() and 0x01) shl 4) or ((bytes[7].toInt() and 0xFF) ushr 4)]
        chars[22] = ENCODING[((bytes[7].toInt() and 0x0F) shl 1) or ((bytes[8].toInt() and 0xFF) ushr 7)]
        chars[23] = ENCODING[(bytes[8].toInt() and 0x7C) ushr 2]
        chars[24] = ENCODING[((bytes[8].toInt() and 0x03) shl 3) or ((bytes[9].toInt() and 0xFF) ushr 5)]
        chars[25] = ENCODING[bytes[9].toInt() and 0x1F]

        return String(chars)
    }

    companion object {
        private val ENCODING = "0123456789ABCDEFGHJKMNPQRSTVWXYZ".toCharArray()
    }
}
