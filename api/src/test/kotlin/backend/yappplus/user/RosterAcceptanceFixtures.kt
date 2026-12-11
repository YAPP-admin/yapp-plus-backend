package backend.yappplus.user

import org.springframework.jdbc.core.JdbcTemplate

internal fun deleteRosterAcceptanceFixtures(jdbc: JdbcTemplate, generationIds: List<Long>, staffId: Long?) {
    for (generationId in generationIds) {
        jdbc.update(
            """DELETE FROM generation_roster_registration_rows
               WHERE registration_id IN (SELECT id FROM generation_roster_registrations WHERE generation_id = ?)""",
            generationId,
        )
        jdbc.update("DELETE FROM generation_roster_registrations WHERE generation_id = ?", generationId)
        jdbc.update("DELETE FROM generation_roster_entries WHERE generation_id = ?", generationId)
        jdbc.update("DELETE FROM generations WHERE id = ?", generationId)
    }
    if (staffId != null) {
        jdbc.update("DELETE FROM staff_sessions WHERE staff_id = ?", staffId)
        jdbc.update("DELETE FROM staff WHERE id = ?", staffId)
    }
}
