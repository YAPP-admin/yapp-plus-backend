package backend.yappplus.attendance.persistence

import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Repository
import java.sql.Timestamp
import java.time.Instant

internal fun interface AttendanceReportTimeSource {
    fun now(): Instant
}

@Repository
internal class PostgresAttendanceReportTimeSource(private val jdbc: JdbcTemplate) : AttendanceReportTimeSource {
    override fun now(): Instant =
        requireNotNull(jdbc.queryForObject("SELECT clock_timestamp()", Timestamp::class.java)).toInstant()
}
