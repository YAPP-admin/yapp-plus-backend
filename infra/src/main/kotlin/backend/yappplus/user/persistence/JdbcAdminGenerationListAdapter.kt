package backend.yappplus.user.persistence

import backend.yappplus.user.Generation
import backend.yappplus.user.GenerationId
import backend.yappplus.user.application.AdminGenerationDetailPort
import java.time.LocalDate
import backend.yappplus.user.application.AdminGenerationListItem
import backend.yappplus.user.application.AdminGenerationListPort
import backend.yappplus.user.application.AdminGenerationQueryFailedException
import org.springframework.dao.DataAccessException
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Repository

@Repository
internal class JdbcAdminGenerationListAdapter(private val jdbc: JdbcTemplate) : AdminGenerationListPort, AdminGenerationDetailPort {
    override fun findAll(): List<AdminGenerationListItem> = try {
        jdbc.query("SELECT id, number, name FROM generations ORDER BY number DESC, id DESC") { rs, _ ->
            AdminGenerationListItem(GenerationId(rs.getLong("id")), rs.getInt("number"), rs.getString("name"))
        }
    } catch (exception: DataAccessException) {
        throw AdminGenerationQueryFailedException(exception)
    }

    override fun findById(id: GenerationId): Generation? = try {
        jdbc.query(
            "SELECT number, name, activity_started_at, activity_ended_at FROM generations WHERE id = ?",
            { rs, _ ->
                Generation(
                    id, rs.getInt("number"), rs.getString("name"),
                    rs.getObject("activity_started_at", LocalDate::class.java),
                    rs.getObject("activity_ended_at", LocalDate::class.java),
                )
            },
            id.value,
        ).singleOrNull()
    } catch (exception: DataAccessException) {
        throw AdminGenerationQueryFailedException(exception)
    }
}
