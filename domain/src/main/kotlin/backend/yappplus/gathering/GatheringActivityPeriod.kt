package backend.yappplus.gathering

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.time.temporal.TemporalAdjusters

@JvmInline
value class GatheringWeek(val number: Int) {
    init {
        require(number in 1..COUNT) { "Gathering week must be between 1 and $COUNT." }
    }

    companion object {
        const val COUNT = 14
    }
}

/** YAP-193 defines the calendar; COM-03 allows certification of current and past weeks. */
class GatheringActivityPeriod(val recruitmentClosingDate: LocalDate) {
    private val firstMonday = recruitmentClosingDate.with(WEEK_START)

    val endsOn: LocalDate = firstMonday.plusWeeks(GatheringWeek.COUNT.toLong()).minusDays(1)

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
        private val WEEK_START = TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)

        internal fun earliestClosingDateStillActiveOn(date: LocalDate): LocalDate =
            date.with(WEEK_START).minusWeeks((GatheringWeek.COUNT - 1).toLong())
    }
}
