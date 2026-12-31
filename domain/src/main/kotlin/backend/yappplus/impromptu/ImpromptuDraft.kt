package backend.yappplus.impromptu

import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

class InvalidImpromptuException : RuntimeException("Invalid impromptu fields or schedule.")

data class ImpromptuDraft(
    val title: String,
    val body: String,
    val thumbnailReference: String,
    val startsDate: LocalDate,
    val startsTime: LocalTime?,
    val recruitmentDeadlineDate: LocalDate,
    val recruitmentDeadlineTime: LocalTime,
    val capacity: Int,
    val openChatUrl: String?,
) {
    val recruitmentDeadline: Instant
        get() = recruitmentDeadlineDate.atTime(recruitmentDeadlineTime).atZone(SEOUL).toInstant()

    init {
        if (title.isBlank() || title.codePointCount(0, title.length) > 30 ||
            body.isBlank() || body.codePointCount(0, body.length) > 300 ||
            capacity !in 2..30 || thumbnailReference.isBlank() ||
            listOfNotNull(title, body, thumbnailReference, openChatUrl).any { '\u0000' in it } ||
            startsDate.year !in 1..9999 || recruitmentDeadlineDate.year !in 1..9999 ||
            (startsTime != null && (startsTime.second != 0 || startsTime.nano != 0)) ||
            recruitmentDeadlineTime.second != 0 || recruitmentDeadlineTime.nano != 0
        ) throw InvalidImpromptuException()

        val start = impromptuStartBoundary(startsDate, startsTime)
        val pastStart = recruitmentDeadline > start || (startsTime == null && recruitmentDeadline == start)
        if (pastStart) throw InvalidImpromptuException()
    }

    fun requireOpenAt(now: Instant) {
        if (recruitmentDeadline <= now) throw InvalidImpromptuException()
    }

    private companion object {
        val SEOUL: ZoneId = ZoneId.of("Asia/Seoul")
    }
}

fun impromptuStartBoundary(date: LocalDate, time: LocalTime?): Instant =
    (time?.let(date::atTime) ?: date.plusDays(1).atStartOfDay()).atZone(ZoneId.of("Asia/Seoul")).toInstant()
