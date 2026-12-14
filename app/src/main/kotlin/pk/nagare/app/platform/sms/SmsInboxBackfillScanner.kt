package pk.nagare.app.platform.sms

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.provider.Telephony
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import pk.nagare.core.database.NagareDatabase
import pk.nagare.core.model.CaptureSource
import pk.nagare.core.sms.CustomRuleSpec
import pk.nagare.core.sms.PakistaniSmsParser
import pk.nagare.core.sms.ParsedSmsTransaction
import pk.nagare.core.sms.RawSmsInput
import pk.nagare.core.sms.SmsParseResult

data class BackfillCandidate(
    val input: RawSmsInput,
    val parsed: ParsedSmsTransaction,
    val rawHash: String,
    val alreadyCaptured: Boolean,
)

data class BackfillScanSummary(
    val totalScanned: Int,
    val newCandidates: List<BackfillCandidate>,
    val duplicateCount: Int,
    val rejectedCount: Int,
)

/**
 * Dry-run historical SMS inbox scanner (requires READ_SMS requested lazily on user tap).
 */
object SmsInboxBackfillScanner {

    private const val MAX_SCAN_MESSAGES = 2_000

    suspend fun scanDryRun(
        context: Context,
        db: NagareDatabase,
        daysBack: Int,
        customRules: List<CustomRuleSpec>,
    ): BackfillScanSummary = withContext(Dispatchers.IO) {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_SMS) != PackageManager.PERMISSION_GRANTED) {
            error("READ_SMS permission is required to scan inbox")
        }

        val cutoffMs = System.currentTimeMillis() - daysBack.toLong() * 86_400_000L
        val projection = arrayOf(
            Telephony.Sms.ADDRESS,
            Telephony.Sms.BODY,
            Telephony.Sms.DATE,
        )
        val selection = "${Telephony.Sms.DATE} >= ?"
        val selectionArgs = arrayOf(cutoffMs.toString())
        val sortOrder = "${Telephony.Sms.DATE} DESC"

        var totalScanned = 0
        var duplicateCount = 0
        var rejectedCount = 0
        val newCandidates = mutableListOf<BackfillCandidate>()
        val seenHashes = HashSet<String>()

        context.contentResolver.query(
            Telephony.Sms.Inbox.CONTENT_URI,
            projection,
            selection,
            selectionArgs,
            sortOrder,
        )?.use { cursor ->
            val addrIdx = cursor.getColumnIndex(Telephony.Sms.ADDRESS)
            val bodyIdx = cursor.getColumnIndex(Telephony.Sms.BODY)
            val dateIdx = cursor.getColumnIndex(Telephony.Sms.DATE)
            if (addrIdx < 0 || bodyIdx < 0 || dateIdx < 0) return@use

            while (cursor.moveToNext() && totalScanned < MAX_SCAN_MESSAGES) {
                totalScanned++
                val sender = cursor.getString(addrIdx).orEmpty().trim()
                val body = cursor.getString(bodyIdx).orEmpty()
                val dateMs = cursor.getLong(dateIdx)
                if (sender.isEmpty() || body.isBlank()) continue
                // Skip standard 11-digit personal mobile contacts (ignoring spaces/hyphens)
                val normalizedSenderDigits = sender.replace(Regex("[\\s-]"), "")
                if (PERSONAL_MOBILE_REGEX.matches(normalizedSenderDigits)) continue

                val input = RawSmsInput(
                    sender = sender,
                    body = body,
                    receivedAtEpochMs = dateMs,
                    source = CaptureSource.BACKFILL,
                )
                when (val result = PakistaniSmsParser.parse(input, customRules)) {
                    is SmsParseResult.Matched -> {
                        val scopeKey = "${result.transaction.provider.name}:${result.transaction.type.name}"
                        val alreadyInDb = db.captureDao().findByHash(result.rawHash) != null ||
                            (result.transaction.externalRefId != null &&
                                db.transactionDao().findByExternalRef(
                                    scopeKey,
                                    result.transaction.externalRefId!!,
                                ) != null)
                        if (alreadyInDb || !seenHashes.add(result.rawHash)) {
                            duplicateCount++
                        } else {
                            newCandidates += BackfillCandidate(
                                input = input,
                                parsed = result.transaction,
                                rawHash = result.rawHash,
                                alreadyCaptured = false,
                            )
                        }
                    }
                    is SmsParseResult.Rejected -> rejectedCount++
                    is SmsParseResult.Unrecognized -> Unit
                }
            }
        }

        // Return candidates in chronological order so running balances import cleanly
        BackfillScanSummary(
            totalScanned = totalScanned,
            newCandidates = newCandidates.asReversed(),
            duplicateCount = duplicateCount,
            rejectedCount = rejectedCount,
        )
    }

    private val PERSONAL_MOBILE_REGEX = Regex("""^(?:\+92|0092|0)3\d{9}$""")
}
