package pk.nagare.app.feature.ledger

import android.app.Activity
import android.content.ClipData
import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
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

    suspend fun exportAndShare(
        context: Context,
        rows: List<TransactionSummaryRow>,
        runningBalances: Map<String, Long>,
    ): Result<Int> = runCatching {
        val file = withContext(Dispatchers.IO) {
            val dir = File(context.cacheDir, "exports").apply { mkdirs() }
            // Prune previous cached export files
            dir.listFiles()?.forEach { old -> runCatching { old.delete() } }

            val target = File(dir, "nagare-statement-${System.currentTimeMillis()}.csv")
            val sb = StringBuilder(rows.size * 128 + 256)
            sb.append('\uFEFF') // UTF-8 BOM for Excel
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
                        csvTextCell(row.type ?: row.entryKind),
                        amtPkr, // Numeric cells stay raw so negative balances remain numeric in Excel/Sheets
                        feePkr,
                        row.amountPaisa.toString(),
                        csvTextCell(row.accountName ?: "Paid directly"),
                        csvTextCell(row.counterAccountName.orEmpty()),
                        csvTextCell(row.categoryName.orEmpty()),
                        csvTextCell(row.personName.orEmpty()),
                        csvTextCell(row.merchant.orEmpty()),
                        csvTextCell(row.note.orEmpty()),
                        csvTextCell(row.source),
                        csvTextCell(row.externalRefId.orEmpty()),
                        runBal,
                    ).joinToString(","),
                )
            }
            target.writeText(sb.toString(), Charsets.UTF_8)
            target
        }

        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val shareIntent = Intent(Intent.ACTION_SEND).apply {
            type = "text/csv"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, "Nagare Statement (${rows.size} entries)")
            clipData = ClipData.newRawUri("Nagare Statement CSV", uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val chooser = Intent.createChooser(shareIntent, "Export Nagare Statement").apply {
            if (context !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(chooser)
        rows.size
    }

    /** Protects text cells against CSV formula injection (including leading control chars like tab/CR/LF). */
    private fun csvTextCell(value: String): String {
        val trimmedLeadingCtrl = value.trimStart('\t', '\r', '\n', ' ')
        val needsFormulaGuard = value.isNotEmpty() && (
            value[0] in charArrayOf('=', '+', '-', '@', '\t', '\r', '\n') ||
                (trimmedLeadingCtrl.isNotEmpty() && trimmedLeadingCtrl[0] in charArrayOf('=', '+', '-', '@'))
            )
        val safe = if (needsFormulaGuard) "'$value" else value
        return if (safe.any { it == ',' || it == '"' || it == '\n' || it == '\r' }) {
            "\"${safe.replace("\"", "\"\"")}\""
        } else {
            safe
        }
    }
}
