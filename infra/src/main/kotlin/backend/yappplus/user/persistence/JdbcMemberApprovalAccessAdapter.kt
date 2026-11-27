package backend.yappplus.user.persistence

import backend.yappplus.user.MemberReviewStatus
import backend.yappplus.user.UserId
import backend.yappplus.user.application.MemberApprovalQueryPort
import backend.yappplus.user.application.MemberApprovalCheckUnavailableException
import org.springframework.dao.DataAccessException
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Repository
import org.springframework.transaction.TransactionException

@Repository
internal class JdbcMemberApprovalAccessAdapter(private val jdbc: JdbcTemplate) : MemberApprovalQueryPort {
    override fun findReviewStatus(userId: UserId): MemberReviewStatus? = try {
        jdbc.query("""SELECT m.review_status FROM users u LEFT JOIN members m ON m.user_id = u.id
            WHERE u.id = ? AND u.deleted_at IS NULL""".trimIndent(),
            { rs, _ -> rs.getString("review_status")?.let(MemberReviewStatus::valueOf) }, userId.value).firstOrNull()
    } catch (error: DataAccessException) {
        throw MemberApprovalCheckUnavailableException(error)
    } catch (error: TransactionException) {
        throw MemberApprovalCheckUnavailableException(error)
    } catch (error: IllegalArgumentException) {
        throw MemberApprovalCheckUnavailableException(error)
    }
}
