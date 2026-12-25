package backend.yappplus.gathering

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.time.temporal.TemporalAdjusters

@JvmInline
value class GatheringWeek(val number: Int) {
    init {
        require(number > 0) { "Gathering week must be positive." }
    }


}

/** YAP-193 defines the calendar; COM-03 allows certification of current and past weeks. */
class GatheringActivityPeriod(val recruitmentClosingDate: LocalDate, endDate: LocalDate? = null) {
    private val firstMonday = recruitmentClosingDate.with(WEEK_START)

    val endsOn: LocalDate = endDate ?: firstMonday.plusWeeks(LEGACY_WEEKS.toLong()).minusDays(1)
    val weekCount = ChronoUnit.WEEKS.between(firstMonday, endsOn).toInt() + 1

    internal fun weekStartsOn(week: GatheringWeek): LocalDate =
        firstMonday.plusWeeks((week.number - 1).toLong())

    fun weekOn(date: LocalDate): GatheringWeek? {
        if (date < recruitmentClosingDate || date > endsOn) return null
        return GatheringWeek(ChronoUnit.WEEKS.between(firstMonday, date).toInt() + 1)
    }

    fun canSelectWeek(week: GatheringWeek, on: LocalDate): Boolean {
        val currentWeek = weekOn(on) ?: return false
        return week.number <= currentWeek.number
    }

    companion object {
        private const val LEGACY_WEEKS = 14
        private val WEEK_START = TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)

        internal fun earliestClosingDateStillActiveOn(date: LocalDate): LocalDate =
            date.with(WEEK_START).minusWeeks((LEGACY_WEEKS - 1).toLong())
    }
}
