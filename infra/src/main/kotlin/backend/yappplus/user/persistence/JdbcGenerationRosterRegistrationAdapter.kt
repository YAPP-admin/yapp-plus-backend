package backend.yappplus.user.persistence

import backend.yappplus.user.application.GenerationRosterAction
import backend.yappplus.user.application.GenerationRosterBatch
import backend.yappplus.user.application.GenerationRosterConflictException
import backend.yappplus.user.application.GenerationRosterNotFoundException
import backend.yappplus.user.application.GenerationRosterPersistenceException
import backend.yappplus.user.application.GenerationRosterRegistrationPort
import backend.yappplus.user.application.GenerationRosterRegistrationResult
import backend.yappplus.user.application.GenerationRosterRowResult
import backend.yappplus.user.application.ValidatedGenerationRosterRow
import org.springframework.dao.DataAccessException
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Repository
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.TransactionException
import org.springframework.transaction.support.TransactionTemplate
import java.sql.Timestamp
import java.time.Clock

@Repository
internal class JdbcGenerationRosterRegistrationAdapter(
    private val jdbc: JdbcTemplate,
    transactionManager: PlatformTransactionManager,
    private val clock: Clock = Clock.systemUTC(),
) : GenerationRosterRegistrationPort {
    private val transactions = TransactionTemplate(transactionManager)

    override fun register(batch: GenerationRosterBatch): GenerationRosterRegistrationResult {
        try {
            return requireNotNull(transactions.execute { registerAtomically(batch) })
        } catch (exception: DataIntegrityViolationException) {
            throw GenerationRosterConflictException("Generation roster changed during registration.", exception)
        } catch (exception: DataAccessException) {
            throw GenerationRosterPersistenceException(exception)
        } catch (exception: TransactionException) {
            throw GenerationRosterPersistenceException(exception)
        }
    }

    private fun registerAtomically(batch: GenerationRosterBatch): GenerationRosterRegistrationResult {
        val generationId = batch.generationId.value
        val generationExists = jdbc.queryForObject(
            "SELECT EXISTS (SELECT 1 FROM generations WHERE id = ?)", Boolean::class.java, generationId,
        ) == true
        if (!generationExists) throw GenerationRosterNotFoundException()

        val orderedRows = batch.rows.sortedBy { it.phoneNumber.value }
        val existing = findAndLockExisting(generationId, orderedRows)
        if (existing.values.any { it.status != "AVAILABLE" }) {
            throw GenerationRosterConflictException("A roster entry is already matched or cancelled.")
        }

        val changedAt = Timestamp.from(clock.instant())
        val registrationId = requireNotNull(jdbc.queryForObject(
            """INSERT INTO generation_roster_registrations
               (generation_id, registered_by_staff_id, registered_at, row_count)
               VALUES (?, ?, ?, ?) RETURNING id""".trimIndent(),
            Long::class.java, generationId, batch.actorStaffId.value, changedAt, batch.rows.size,
        ))

        val resultsByRowId = mutableMapOf<String, GenerationRosterRowResult>()
        val audits = mutableListOf<AuditRow>()
        orderedRows.forEach { row ->
            val previous = existing[row.phoneNumber.value]
            val action: GenerationRosterAction
            val entryId: Long
            if (previous == null) {
                action = GenerationRosterAction.CREATED
                entryId = requireNotNull(jdbc.queryForObject(
                    """INSERT INTO generation_roster_entries
                       (generation_id, name, phone_number, position, roster_role, status,
                        registered_by_staff_id, created_at, updated_at)
                       VALUES (?, ?, ?, ?, ?, 'AVAILABLE', ?, ?, ?) RETURNING id""".trimIndent(),
                    Long::class.java, generationId, row.name, row.phoneNumber.value,
                    row.position.name, row.role.name, batch.actorStaffId.value, changedAt, changedAt,
                ))
            } else {
                entryId = previous.id
                action = if (previous.name == row.name && previous.position == row.position.name && previous.role == row.role.name) {
                    GenerationRosterAction.UNCHANGED
                } else {
                    jdbc.update(
                        """UPDATE generation_roster_entries
                           SET name = ?, position = ?, roster_role = ?, updated_at = ?
                           WHERE id = ? AND status = 'AVAILABLE'""".trimIndent(),
                        row.name, row.position.name, row.role.name, changedAt, entryId,
                    ).takeIf { it == 1 } ?: throw GenerationRosterConflictException("Roster entry changed during registration.")
                    GenerationRosterAction.UPDATED
                }
            }
            resultsByRowId[row.clientRowId] = GenerationRosterRowResult(row.clientRowId, entryId, action)
            audits += AuditRow(registrationId, entryId, row, action, previous, batch.actorStaffId.value, changedAt)
        }
        insertAudits(audits)
        return GenerationRosterRegistrationResult(
            registrationId = registrationId,
            generationId = generationId,
            rows = batch.rows.map { resultsByRowId.getValue(it.clientRowId) },
        )
    }

    private fun findAndLockExisting(
        generationId: Long,
        rows: List<ValidatedGenerationRosterRow>,
    ): Map<String, ExistingRoster> {
        val placeholders = List(rows.size) { "?" }.joinToString(", ")
        val arguments = arrayOf<Any>(generationId, *rows.map { it.phoneNumber.value }.toTypedArray())
        return jdbc.query(
            """SELECT id, name, phone_number, position, roster_role, status
               FROM generation_roster_entries
               WHERE generation_id = ? AND phone_number IN ($placeholders)
               ORDER BY phone_number FOR UPDATE""".trimIndent(),
            { rs, _ -> ExistingRoster(
                id = rs.getLong("id"),
                name = rs.getString("name"),
                phoneNumber = rs.getString("phone_number"),
                position = rs.getString("position"),
                role = rs.getString("roster_role"),
                status = rs.getString("status"),
            ) },
            *arguments,
        ).associateBy { it.phoneNumber }
    }

    private fun insertAudits(rows: List<AuditRow>) {
        jdbc.batchUpdate(
            """INSERT INTO generation_roster_registration_rows
               (registration_id, roster_entry_id, client_row_id, action,
                before_name, before_phone_number, before_position, before_role,
                after_name, after_phone_number, after_position, after_role,
                changed_by_staff_id, changed_at)
               VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""".trimIndent(),
            rows,
            rows.size,
        ) { statement, audit ->
            statement.setLong(1, audit.registrationId)
            statement.setLong(2, audit.entryId)
            statement.setString(3, audit.row.clientRowId)
            statement.setString(4, audit.action.name)
            statement.setString(5, audit.previous?.name)
            statement.setString(6, audit.previous?.phoneNumber)
            statement.setString(7, audit.previous?.position)
            statement.setString(8, audit.previous?.role)
            statement.setString(9, audit.row.name)
            statement.setString(10, audit.row.phoneNumber.value)
            statement.setString(11, audit.row.position.name)
            statement.setString(12, audit.row.role.name)
            statement.setLong(13, audit.actorId)
            statement.setTimestamp(14, audit.changedAt)
        }
    }

    private data class ExistingRoster(
        val id: Long,
        val name: String?,
        val phoneNumber: String,
        val position: String?,
        val role: String?,
        val status: String,
    )

    private data class AuditRow(
        val registrationId: Long,
        val entryId: Long,
        val row: ValidatedGenerationRosterRow,
        val action: GenerationRosterAction,
        val previous: ExistingRoster?,
        val actorId: Long,
        val changedAt: Timestamp,
    )
}
