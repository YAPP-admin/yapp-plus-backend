package backend.yappplus.user.persistence

import backend.yappplus.user.GenerationId
import backend.yappplus.user.GenerationRosterRole
import backend.yappplus.user.Position
import backend.yappplus.user.application.GenerationRosterListCursor
import backend.yappplus.user.application.GenerationRosterListItem
import backend.yappplus.user.application.GenerationRosterListPort
import backend.yappplus.user.application.GenerationRosterListRecord
import backend.yappplus.user.application.GenerationRosterNotFoundException
import backend.yappplus.user.application.GenerationRosterQueryFailedException
import org.springframework.dao.DataAccessException
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Repository
import java.sql.Timestamp

@Repository
internal class JdbcGenerationRosterListAdapter(private val jdbc: JdbcTemplate) : GenerationRosterListPort {
    override fun findAvailable(
        generationId: GenerationId,
        cursor: GenerationRosterListCursor?,
        limit: Int,
    ): List<GenerationRosterListRecord> {
        try {
            val exists = jdbc.queryForObject(
                "SELECT EXISTS (SELECT 1 FROM generations WHERE id = ?)", Boolean::class.java, generationId.value,
            ) == true
            if (!exists) throw GenerationRosterNotFoundException()

            val predicate = if (cursor == null) "" else "AND (created_at, id) < (?, ?)"
            val args: Array<Any> = if (cursor == null) arrayOf(generationId.value, limit)
            else arrayOf(generationId.value, Timestamp.from(cursor.createdAt), cursor.rosterEntryId, limit)
            return jdbc.query(
                """SELECT id, name, phone_number, position, roster_role, created_at
                   FROM generation_roster_entries
                   WHERE generation_id = ? AND status = 'AVAILABLE'
                     AND name IS NOT NULL AND phone_number IS NOT NULL
                     $predicate
                   ORDER BY created_at DESC, id DESC
                   LIMIT ?""".trimIndent(),
                { rs, _ ->
                    GenerationRosterListRecord(
                        item = GenerationRosterListItem(
                            rosterEntryId = rs.getLong("id"),
                            name = rs.getString("name"),
                            phoneNumber = rs.getString("phone_number"),
                            generationId = generationId.value,
                            position = rs.getString("position")?.let(Position::valueOf),
                            role = rs.getString("roster_role")?.let(GenerationRosterRole::valueOf),
                        ),
                        createdAt = rs.getTimestamp("created_at").toInstant(),
                    )
                },
                *args,
            )
        } catch (exception: DataAccessException) {
            throw GenerationRosterQueryFailedException(exception)
        }
    }
}
