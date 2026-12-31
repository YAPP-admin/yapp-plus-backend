package backend.yappplus.impromptu

import backend.yappplus.impromptu.application.AdminImpromptuVisibilityPort
import backend.yappplus.impromptu.application.ImpromptuNotFoundException
import backend.yappplus.impromptu.application.ImpromptuUnavailableException
import org.springframework.dao.DataAccessException
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Repository
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.TransactionException
import org.springframework.transaction.support.TransactionTemplate
import java.time.Clock
import java.time.ZoneOffset

@Repository
internal class PostgresAdminImpromptuVisibilityAdapter(
    private val jdbc: JdbcTemplate,
    manager: PlatformTransactionManager,
    private val clock: Clock,
) : AdminImpromptuVisibilityPort {
    private val writes = TransactionTemplate(manager)

    override fun setHiddenReason(id: Long, reason: String?) {
        try {
            writes.executeWithoutResult {
                val hidden = jdbc.query(
                    """
                    SELECT admin_hidden_at IS NOT NULL
                    FROM impromptu
                    WHERE id = ? AND deleted_at IS NULL
                    FOR UPDATE
                    """.trimIndent(),
                    { row, _ -> row.getBoolean(1) }, id,
                ).singleOrNull() ?: throw ImpromptuNotFoundException()

                if (hidden != (reason != null)) {
                    val hiddenAt = reason?.let { clock.instant().atOffset(ZoneOffset.UTC) }
                    jdbc.update(
                        "UPDATE impromptu SET admin_hidden_at = ?, admin_hidden_reason = ? WHERE id = ?",
                        hiddenAt, reason, id,
                    )
                }
            }
        } catch (failure: DataAccessException) {
            throw ImpromptuUnavailableException(failure)
        } catch (failure: TransactionException) {
            throw ImpromptuUnavailableException(failure)
        }
    }
}
