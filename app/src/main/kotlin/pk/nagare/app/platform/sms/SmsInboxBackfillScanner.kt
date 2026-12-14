package pk.nagare.app.platform.sms

import android.content.Context
import android.provider.Telephony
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

    suspend fun scanDryRun(
        context: Context,
        db: NagareDatabase,
        daysBack: Int,
        customRules: List<CustomRuleSpec>,
    ): BackfillScanSummary = withContext(Dispatchers.IO) {
        val cutoffMs = System.currentTimeMillis() - daysBack.toLong() * 86_400_000L
        val projection = arrayOf(
            Telephony.Sms.ADDRESS,
            Telephony.Sms.BODY,
            Telephony.Sms.DATE,
        )
        val selection = "${Telephony.Sms.DATE} >= ?"
        val selectionArgs = arrayOf(cutoffMs.toString())
        val sortOrder = "${Telephony.Sms.DATE} ASC"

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
            while (cursor.moveToNext()) {
                totalScanned++
                val sender = cursor.getString(addrIdx).orEmpty().trim()
                val body = cursor.getString(bodyIdx).orEmpty()
                val dateMs = cursor.getLong(dateIdx)
                if (sender.isEmpty() || body.isBlank()) continue
                // Skip standard 11-digit personal mobile contacts
                if (PERSONAL_MOBILE_REGEX.matches(sender)) continue

                val input = RawSmsInput(
                    sender = sender,
                    body = body,
                    receivedAtEpochMs = dateMs,
                    source = CaptureSource.BACKFILL,
                )
                when (val result = PakistaniSmsParser.parse(input, customRules)) {
                    is SmsParseResult.Matched -> {
                        val alreadyInDb = db.captureDao().findByHash(result.rawHash) != null ||
                            (result.transaction.externalRefId != null &&
                                db.transactionDao().findByExternalRef(
                                    result.transaction.provider.name,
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

        BackfillScanSummary(
            totalScanned = totalScanned,
            newCandidates = newCandidates,
            duplicateCount = duplicateCount,
            rejectedCount = rejectedCount,
        )
    }

    private val PERSONAL_MOBILE_REGEX = Regex("""^(?:\+92|0)3\d{9}$""")
}
