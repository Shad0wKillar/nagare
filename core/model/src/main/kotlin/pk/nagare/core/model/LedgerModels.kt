package pk.nagare.core.model

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.TemporalAdjusters

enum class BookClass {
    ASSET,
    LIABILITY,
    INCOME,
    EXPENSE,
    EQUITY,
}

enum class SystemLedgerRole {
    INCOME_ROOT,
    EXPENSE_ROOT,
    FEES_EXPENSE,
    OPENING_EQUITY,
    ADJUSTMENT_EQUITY,
}

enum class AccountKind {
    CASH,
    JAZZCASH,
    EASYPAISA,
    BANK,
    CARD,
    SAVINGS,
    MOBILE_WALLET,
    OTHER,
}

enum class TransactionType {
    INFLOW,
    OUTFLOW,
    TRANSFER,
    IOU_GIVEN,
    IOU_RECEIVED,
    IOU_SETTLEMENT,
    BILL_PAYMENT,
    BILL_EXPENSE,
    BILL_ADVANCE,
}

enum class EntryKind {
    BUSINESS,
    OPENING,
    ADJUSTMENT,
    BILL_ALLOCATION,
}

enum class IouScheduleKind {
    REGULAR,
    CUSTOM,
}

enum class RecurrenceUnit {
    DAY,
    WEEK,
    MONTH,
}

enum class BillKind {
    ELECTRICITY,
    GAS,
    INTERNET,
    RENT,
    WATER,
    SCHOOL_FEE,
    MOBILE,
    OTHER,
}

enum class BillAmountMode {
    FIXED,
    VARIABLE,
}

enum class BillCycleStatus {
    UPCOMING,
    DUE_NEEDS_AMOUNT,
    DUE,
    OVERDUE,
    PARTIAL,
    PAID,
    SKIPPED,
}

enum class BillFundingStatus {
    UNFUNDED,
    PARTIALLY_FUNDED,
    FULLY_FUNDED,
    OVERFUNDED,
}

enum class BillJournalRole {
    ADVANCE,
    ADVANCE_REFUND,
    SHARE_RECEIVABLE,
    REIMBURSEMENT,
    PERSONAL_EXPENSE,
    PROVIDER_PAYMENT,
    DIRECT_EXTERNAL_SETTLEMENT,
}

enum class LedgerState {
    DRAFT,
    POSTED,
}

enum class FeeTreatment {
    NONE,
    ADDED_TO_SOURCE,
    WITHHELD_FROM_DESTINATION,
}

enum class TransactionSource {
    MANUAL,
    SMS,
    NOTIFICATION,
    VOICE,
}

enum class PostingComponent {
    PRINCIPAL,
    FEE,
    OPENING,
    ADJUSTMENT,
}

enum class CategoryKind {
    EXPENSE,
    INCOME,
}

enum class BalanceKind {
    LEDGER,
    AVAILABLE,
    UNKNOWN,
}

enum class CaptureSource {
    SMS,
    NOTIFICATION,
    SIMULATOR,
    BACKFILL,
}

enum class ParseStatus {
    RECEIVED,
    PARSED,
    NEEDS_REVIEW,
    IGNORED,
    FAILED,
    DUPLICATE,
}

enum class SyncOutboxState {
    WAITING_FOR_GATEWAY,
    PENDING,
    IN_FLIGHT,
    ACKED,
    CONFLICT,
    FAILED_PERMANENT,
}

enum class VoiceJobState {
    CAPTURING,
    READY,
    TRANSCRIBING,
    INTERPRETING,
    AWAITING_CLARIFICATION,
    APPLIED,
    FAILED,
    CANCELLED,
}

enum class PeriodKind {
    WEEK,
    MONTH,
    YEAR,
}

data class PeriodRange(
    val startEpochMs: Long,
    val endExclusiveEpochMs: Long,
    val label: String,
)

object KarachiCalendar {
    val ZONE: ZoneId = ZoneId.of("Asia/Karachi")

    fun localDate(epochMs: Long): LocalDate =
        Instant.ofEpochMilli(epochMs).atZone(ZONE).toLocalDate()

    fun rangeFor(kind: PeriodKind, referenceDate: LocalDate, offsetPeriods: Int = 0): PeriodRange {
        return when (kind) {
            PeriodKind.WEEK -> {
                val weekStart = referenceDate
                    .with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
                    .plusWeeks(offsetPeriods.toLong())
                val weekEnd = weekStart.plusWeeks(1)
                PeriodRange(
                    startEpochMs = weekStart.atStartOfDay(ZONE).toInstant().toEpochMilli(),
                    endExclusiveEpochMs = weekEnd.atStartOfDay(ZONE).toInstant().toEpochMilli(),
                    label = "${weekStart.dayOfMonth} ${weekStart.month.name.take(3).lowercase().replaceFirstChar { it.uppercase() }} – ${weekEnd.minusDays(1).dayOfMonth} ${weekEnd.minusDays(1).month.name.take(3).lowercase().replaceFirstChar { it.uppercase() }}",
                )
            }
            PeriodKind.MONTH -> {
                val monthStart = referenceDate.withDayOfMonth(1).plusMonths(offsetPeriods.toLong())
                val monthEnd = monthStart.plusMonths(1)
                val monthName = monthStart.month.name.take(3).lowercase().replaceFirstChar { it.uppercase() }
                PeriodRange(
                    startEpochMs = monthStart.atStartOfDay(ZONE).toInstant().toEpochMilli(),
                    endExclusiveEpochMs = monthEnd.atStartOfDay(ZONE).toInstant().toEpochMilli(),
                    label = "$monthName ${monthStart.year}",
                )
            }
            PeriodKind.YEAR -> {
                val yearStart = LocalDate.of(referenceDate.year + offsetPeriods, 1, 1)
                val yearEnd = yearStart.plusYears(1)
                PeriodRange(
                    startEpochMs = yearStart.atStartOfDay(ZONE).toInstant().toEpochMilli(),
                    endExclusiveEpochMs = yearEnd.atStartOfDay(ZONE).toInstant().toEpochMilli(),
                    label = yearStart.year.toString(),
                )
            }
        }
    }

    fun bucketsFor(kind: PeriodKind, range: PeriodRange): List<PeriodRange> {
        val startDate = localDate(range.startEpochMs)
        return when (kind) {
            PeriodKind.WEEK -> (0L until 7L).map { day ->
                val d = startDate.plusDays(day)
                PeriodRange(
                    startEpochMs = d.atStartOfDay(ZONE).toInstant().toEpochMilli(),
                    endExclusiveEpochMs = d.plusDays(1).atStartOfDay(ZONE).toInstant().toEpochMilli(),
                    label = d.dayOfWeek.name.take(3).lowercase().replaceFirstChar { it.uppercase() },
                )
            }
            PeriodKind.MONTH -> {
                // 4–5 weekly buckets covering the month cleanly
                val endDate = localDate(range.endExclusiveEpochMs)
                val result = mutableListOf<PeriodRange>()
                var cursor = startDate
                var idx = 1
                while (cursor.isBefore(endDate)) {
                    val next = minOf(cursor.plusDays(7), endDate)
                    result += PeriodRange(
                        startEpochMs = cursor.atStartOfDay(ZONE).toInstant().toEpochMilli(),
                        endExclusiveEpochMs = next.atStartOfDay(ZONE).toInstant().toEpochMilli(),
                        label = "W$idx",
                    )
                    cursor = next
                    idx++
                }
                result
            }
            PeriodKind.YEAR -> (0L until 12L).map { m ->
                val d = startDate.plusMonths(m)
                PeriodRange(
                    startEpochMs = d.atStartOfDay(ZONE).toInstant().toEpochMilli(),
                    endExclusiveEpochMs = d.plusMonths(1).atStartOfDay(ZONE).toInstant().toEpochMilli(),
                    label = d.month.name.take(3).lowercase().replaceFirstChar { it.uppercase() },
                )
            }
        }
    }
}
