package backend.yappplus.impromptu

import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

class InvalidImpromptuException : RuntimeException("Invalid impromptu fields or schedule.")

data class ImpromptuDraft(
    val title: String,
    val body: String,
    val thumbnailReference: String?,
    val startsDate: LocalDate,
    val startsTime: LocalTime?,
    val recruitmentDeadlineDate: LocalDate,
    val recruitmentDeadlineTime: LocalTime,
    val capacity: Int,
    val openChatUrl: String?,
) {
    private val recruitment = ImpromptuRecruitment(recruitmentDeadlineDate, recruitmentDeadlineTime, capacity)
    val recruitmentDeadline: Instant
        get() = recruitment.deadline

    init {
        if (title.isBlank() || title.codePointCount(0, title.length) > 30 ||
            body.isBlank() || body.codePointCount(0, body.length) > 300 ||
            thumbnailReference?.isBlank() == true ||
            listOfNotNull(title, body, thumbnailReference, openChatUrl).any { '\u0000' in it } ||
            startsDate.year !in 1..9999 ||
            (startsTime != null && (startsTime.second != 0 || startsTime.nano != 0))
        ) throw InvalidImpromptuException()

        recruitment.requireWithinSchedule(startsDate, startsTime)
    }

    fun requireOpenAt(now: Instant) = recruitment.requireOpenAt(now)
}

data class ImpromptuRecruitment(val deadlineDate: LocalDate, val deadlineTime: LocalTime, val capacity: Int) {
    init {
        if (deadlineDate.year !in 1..9999 || deadlineTime.second != 0 || deadlineTime.nano != 0 || capacity !in 2..30) {
            throw InvalidImpromptuException()
        }
    }

    val deadline: Instant = deadlineDate.atTime(deadlineTime).atZone(SEOUL).toInstant()

    fun requireOpenAt(now: Instant) {
        if (deadline <= now) throw InvalidImpromptuException()
    }

    fun requireWithinSchedule(startsDate: LocalDate, startsTime: LocalTime?) {
        val start = impromptuStartBoundary(startsDate, startsTime)
        if (deadline > start || (startsTime == null && deadline == start)) throw InvalidImpromptuException()
    }
}

private val SEOUL: ZoneId = ZoneId.of("Asia/Seoul")

fun impromptuStartBoundary(date: LocalDate, time: LocalTime?): Instant =
    (time?.let(date::atTime) ?: date.plusDays(1).atStartOfDay()).atZone(SEOUL).toInstant()
