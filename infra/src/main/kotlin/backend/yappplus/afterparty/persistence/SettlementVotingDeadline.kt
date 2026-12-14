package backend.yappplus.afterparty.persistence

import backend.yappplus.afterparty.application.SettlementNotFoundException
import backend.yappplus.afterparty.application.SettlementVotingOpenException
import org.springframework.jdbc.core.JdbcTemplate
import java.time.Clock
import java.time.Instant
import java.time.temporal.ChronoUnit

internal fun JdbcTemplate.requireSettlementOpen(afterpartyId: Long, clock: Clock, lockDeadline: Boolean = false): Instant {
    // Keep the deadline stable until the enclosing write commits, even if staff reschedules voting.
    val lock = if (lockDeadline) " FOR SHARE" else ""
    val deadline = query("SELECT deadline FROM afterparties WHERE id=?$lock",
        { row, _ -> row.getTimestamp(1).toInstant() }, afterpartyId).singleOrNull()
        ?: throw SettlementNotFoundException()
    val now = clock.instant().truncatedTo(ChronoUnit.MICROS)
    if (now < deadline) throw SettlementVotingOpenException()
    return now
}
