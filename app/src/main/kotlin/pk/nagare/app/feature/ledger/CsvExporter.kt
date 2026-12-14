package pk.nagare.app.feature.ledger

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import pk.nagare.core.database.dao.TransactionSummaryRow
import pk.nagare.core.model.KarachiCalendar
import java.io.File
import java.math.BigDecimal
import java.time.Instant
import java.time.format.DateTimeFormatter
import java.util.Locale

object CsvExporter {
    private val DateFmt = DateTimeFormatter.ofPattern("yyyy-MM-dd", Locale.US)
    private val TimeFmt = DateTimeFormatter.ofPattern("HH:mm:ss", Locale.US)

    fun exportAndShare(
        context: Context,
        rows: List<TransactionSummaryRow>,
        runningBalances: Map<String, Long>,
    ): Result<Int> = runCatching {
        val dir = File(context.cacheDir, "exports").apply { mkdirs() }
        val file = File(dir, "nagare-statement-${System.currentTimeMillis()}.csv")

        val sb = StringBuilder()
        // UTF-8 BOM for clean Excel opening
        sb.append('\uFEFF')
        sb.appendLine(
            "Date,Time,Type,Amount_PKR,Fee_PKR,Amount_Paisa,Account,Destination_Account,Category,Person,Merchant,Note,Source,External_Ref,Running_Balance_PKR",
        )
        for (row in rows) {
            val zoned = Instant.ofEpochMilli(row.occurredAtEpochMs).atZone(KarachiCalendar.ZONE)
            val amtPkr = BigDecimal.valueOf(row.amountPaisa, 2).toPlainString()
            val feePkr = BigDecimal.valueOf(row.feePaisa, 2).toPlainString()
            val runBal = runningBalances[row.id]?.let { BigDecimal.valueOf(it, 2).toPlainString() }.orEmpty()
            sb.appendLine(
                listOf(
                    DateFmt.format(zoned),
                    TimeFmt.format(zoned),
                    row.type ?: row.entryKind,
                    amtPkr,
                    feePkr,
                    row.amountPaisa.toString(),
                    row.accountName,
                    row.counterAccountName.orEmpty(),
                    row.categoryName.orEmpty(),
                    row.personName.orEmpty(),
                    row.merchant.orEmpty(),
                    row.note.orEmpty(),
                    row.source,
                    row.externalRefId.orEmpty(),
                    runBal,
                ).joinToString(",") { csvEscape(it) },
            )
        }
        file.writeText(sb.toString(), Charsets.UTF_8)

        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/csv"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, "Nagare Statement (${rows.size} entries)")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(Intent.createChooser(intent, "Export Nagare Statement"))
        rows.size
    }

    private fun csvEscape(value: String): String {
        val safe = if (value.isNotEmpty() && value[0] in charArrayOf('=', '+', '-', '@')) "'$value" else value
        return if (safe.any { it == ',' || it == '"' || it == '\n' || it == '\r' }) {
            "\"${safe.replace("\"", "\"\"")}\""
        } else {
            safe
        }
    }
}
