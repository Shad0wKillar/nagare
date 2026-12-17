package pk.nagare.core.model

import java.time.LocalDate
import java.time.YearMonth

data class PlannedInstallment(
    val installmentNo: Int,
    val dueEpochDay: Long,
    val principalPaisa: Long,
    val notes: String? = null,
)

data class InstallmentProgress(
    val installmentNo: Int,
    val dueEpochDay: Long,
    val principalPaisa: Long,
    val paidPaisa: Long,
    val remainingPaisa: Long,
    val notes: String? = null,
) {
    val isPaid: Boolean get() = remainingPaisa == 0L
    val isPartial: Boolean get() = paidPaisa > 0L && remainingPaisa > 0L
}

data class InstallmentPlanSummary(
    val totalCount: Int,
    val paidCount: Int,
    val remainingCount: Int,
    val totalPrincipalPaisa: Long,
    val paidPaisa: Long,
    val remainingPaisa: Long,
    val nextInstallmentNo: Int?,
    val nextDueEpochDay: Long?,
    val nextRemainingPaisa: Long,
    val items: List<InstallmentProgress>,
)

/**
 * Pure deterministic calculator for installment schedules and progress.
 * All money math uses exact integer paisa — never Float or Double.
 */
object InstallmentScheduleCalculator {

    fun generateRegularSchedule(
        totalPrincipalPaisa: Long,
        installmentCount: Int,
        firstDueDate: LocalDate,
        intervalUnit: RecurrenceUnit = RecurrenceUnit.MONTH,
        intervalCount: Int = 1,
        anchorDayOfMonth: Int = firstDueDate.dayOfMonth,
    ): List<PlannedInstallment> {
        require(totalPrincipalPaisa > 0L) { "Total principal must be positive" }
        require(installmentCount in 2..60) { "Installment count must be between 2 and 60" }
        require(totalPrincipalPaisa >= installmentCount.toLong()) {
            "Total amount is too small to split into $installmentCount installments"
        }
        require(intervalCount > 0) { "Interval count must be positive" }
        require(anchorDayOfMonth in 1..31) { "Anchor day of month must be 1..31" }

        val base = totalPrincipalPaisa / installmentCount.toLong()
        val remainder = totalPrincipalPaisa % installmentCount.toLong()

        return List(installmentCount) { index ->
            // Place remainder on the final installment so early installments stay clean & even
            // unless base would leave remainder > 0, in which case final = base + remainder.
            val amount = if (index == installmentCount - 1) {
                Math.addExact(base, remainder)
            } else {
                base
            }
            val dueDate = computeOccurrenceDate(
                firstDueDate = firstDueDate,
                occurrenceIndex = index,
                intervalUnit = intervalUnit,
                intervalCount = intervalCount,
                anchorDayOfMonth = anchorDayOfMonth,
            )
            PlannedInstallment(
                installmentNo = index + 1,
                dueEpochDay = dueDate.toEpochDay(),
                principalPaisa = amount,
            )
        }
    }

    fun computeOccurrenceDate(
        firstDueDate: LocalDate,
        occurrenceIndex: Int,
        intervalUnit: RecurrenceUnit,
        intervalCount: Int,
        anchorDayOfMonth: Int = firstDueDate.dayOfMonth,
    ): LocalDate {
        require(occurrenceIndex >= 0) { "Occurrence index must be non-negative" }
        require(intervalCount > 0) { "Interval count must be positive" }
        val step = occurrenceIndex.toLong() * intervalCount.toLong()
        return when (intervalUnit) {
            RecurrenceUnit.DAY -> firstDueDate.plusDays(step)
            RecurrenceUnit.WEEK -> firstDueDate.plusWeeks(step)
            RecurrenceUnit.MONTH -> {
                val targetMonth = YearMonth.from(firstDueDate).plusMonths(step)
                val clampedDay = minOf(anchorDayOfMonth.coerceIn(1, 31), targetMonth.lengthOfMonth())
                targetMonth.atDay(clampedDay)
            }
        }
    }

    fun computeProgress(
        installments: List<PlannedInstallment>,
        allocatedPrincipalPaisa: Long,
    ): InstallmentPlanSummary {
        require(allocatedPrincipalPaisa >= 0L) { "Allocated principal cannot be negative" }
        val sorted = installments.sortedBy { it.installmentNo }
        var available = allocatedPrincipalPaisa
        val progress = sorted.map { row ->
            val paid = minOf(available, row.principalPaisa)
            available = Math.subtractExact(available, paid)
            InstallmentProgress(
                installmentNo = row.installmentNo,
                dueEpochDay = row.dueEpochDay,
                principalPaisa = row.principalPaisa,
                paidPaisa = paid,
                remainingPaisa = Math.subtractExact(row.principalPaisa, paid),
                notes = row.notes,
            )
        }
        val totalPrincipal = sorted.fold(0L) { acc, it -> Math.addExact(acc, it.principalPaisa) }
        val paidCount = progress.count { it.isPaid }
        val next = progress.firstOrNull { !it.isPaid }
        return InstallmentPlanSummary(
            totalCount = progress.size,
            paidCount = paidCount,
            remainingCount = progress.size - paidCount,
            totalPrincipalPaisa = totalPrincipal,
            paidPaisa = minOf(allocatedPrincipalPaisa, totalPrincipal),
            remainingPaisa = maxOf(0L, Math.subtractExact(totalPrincipal, allocatedPrincipalPaisa)),
            nextInstallmentNo = next?.installmentNo,
            nextDueEpochDay = next?.dueEpochDay,
            nextRemainingPaisa = next?.remainingPaisa ?: 0L,
            items = progress,
        )
    }
}
