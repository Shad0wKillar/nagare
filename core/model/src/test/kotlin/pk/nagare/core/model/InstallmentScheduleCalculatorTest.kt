package pk.nagare.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDate

class InstallmentScheduleCalculatorTest {

    @Test
    fun unevenSplitPreservesExactPaisaAndMonthEndAnchor() {
        val schedule = InstallmentScheduleCalculator.generateRegularSchedule(
            totalPrincipalPaisa = 1_000_000L, // Rs. 10,000.00
            installmentCount = 3,
            firstDueDate = LocalDate.of(2026, 1, 31),
            intervalUnit = RecurrenceUnit.MONTH,
            intervalCount = 1,
            anchorDayOfMonth = 31,
        )
        assertEquals(3, schedule.size)
        assertEquals(333_333L, schedule[0].principalPaisa)
        assertEquals(333_333L, schedule[1].principalPaisa)
        assertEquals(333_334L, schedule[2].principalPaisa)
        assertEquals(1_000_000L, schedule.sumOf { it.principalPaisa })

        assertEquals(LocalDate.of(2026, 1, 31).toEpochDay(), schedule[0].dueEpochDay)
        assertEquals(LocalDate.of(2026, 2, 28).toEpochDay(), schedule[1].dueEpochDay)
        assertEquals(LocalDate.of(2026, 3, 31).toEpochDay(), schedule[2].dueEpochDay)
    }

    @Test
    fun progressTracksPartialExtraAndFullPayoff() {
        val schedule = InstallmentScheduleCalculator.generateRegularSchedule(
            totalPrincipalPaisa = 1_000_000L,
            installmentCount = 5,
            firstDueDate = LocalDate.of(2026, 1, 15),
        )

        // Partial on installment #1 (Rs. 500 of Rs. 2,000)
        val p1 = InstallmentScheduleCalculator.computeProgress(schedule, 50_000L)
        assertEquals(0, p1.paidCount)
        assertEquals(5, p1.remainingCount)
        assertEquals(1, p1.nextInstallmentNo)
        assertEquals(150_000L, p1.nextRemainingPaisa)

        // Covers #1 fully + Rs. 1,500 into #2 (Rs. 3,500 total)
        val p2 = InstallmentScheduleCalculator.computeProgress(schedule, 350_000L)
        assertEquals(1, p2.paidCount)
        assertEquals(4, p2.remainingCount)
        assertEquals(2, p2.nextInstallmentNo)
        assertEquals(50_000L, p2.nextRemainingPaisa)
        assertEquals(650_000L, p2.remainingPaisa)

        // Full payoff
        val p3 = InstallmentScheduleCalculator.computeProgress(schedule, 1_000_000L)
        assertEquals(5, p3.paidCount)
        assertEquals(0, p3.remainingCount)
        assertNull(p3.nextInstallmentNo)
        assertEquals(0L, p3.nextRemainingPaisa)
        assertEquals(0L, p3.remainingPaisa)
    }
}
