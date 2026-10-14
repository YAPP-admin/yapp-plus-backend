package backend.yappplus.auth.persistence

import backend.yappplus.member.application.AdminAccessPort
import backend.yappplus.member.application.AdminAuthorization
import backend.yappplus.user.MemberReviewStatus
import backend.yappplus.user.MemberRole
import backend.yappplus.user.persistence.MemberJpaRepository
import org.springframework.stereotype.Repository
import java.time.Instant

@Repository
internal class JpaAdminAccessAdapter(
    private val sessionRepository: AuthSessionJpaRepository,
    private val memberRepository: MemberJpaRepository,
) : AdminAccessPort {
    override fun authorize(accessToken: String, now: Instant): AdminAuthorization {
        val session = sessionRepository.findByAccessTokenHash(sha256(accessToken))
            ?: return AdminAuthorization.Unauthorized
        if (session.revokedAt != null || !session.accessExpiresAt.isAfter(now)) {
            return AdminAuthorization.Unauthorized
        }
        val member = memberRepository.findByUser_Id(session.userId)
            ?: return AdminAuthorization.Forbidden
        return if (member.reviewStatus == MemberReviewStatus.APPROVED && member.role == MemberRole.ADMIN) {
            AdminAuthorization.Authorized(session.userId)
        } else {
            AdminAuthorization.Forbidden
        }
    }
}
