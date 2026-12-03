package backend.yappplus.user.application

import backend.yappplus.user.MembershipStatus
import backend.yappplus.user.Position
import backend.yappplus.user.UserId
import java.time.Clock
import java.time.LocalDate
import java.time.ZoneId

data class UserProfileTeam(val id: Long, val name: String)

data class UserProfileMembership(
    val generationId: Long,
    val generationNumber: Int,
    val activityStartedAt: LocalDate,
    val activityEndedAt: LocalDate,
    val status: MembershipStatus,
    val position: Position?,
    val team: UserProfileTeam? = null,
)

data class UserProfileRecord(
    val userId: Long,
    val name: String,
    val memberships: List<UserProfileMembership>,
    val allMembershipsWithdrawn: Boolean = false,
)

data class UserProfileView(
    val userId: Long,
    val name: String,
    val membershipStatus: MembershipStatus?,
    val generationId: Long?,
    val generationNumber: Int?,
    val position: Position?,
    val team: UserProfileTeam? = null,
)

fun interface FindUserProfileUseCase {
    fun find(userId: UserId): UserProfileView
}

fun interface UserProfileQueryPort {
    fun find(userId: UserId): UserProfileRecord?
}

class UserProfileNotFoundException : RuntimeException("User account is no longer available.")
class UserProfileGenerationConflictException : RuntimeException("More than one active generation membership exists.")
class UserProfileUnavailableException(cause: Throwable) : RuntimeException("User profile is temporarily unavailable.", cause)

class UserProfileService(
    private val port: UserProfileQueryPort,
    private val clock: Clock,
) : FindUserProfileUseCase {
    override fun find(userId: UserId): UserProfileView {
        val record = port.find(userId) ?: throw UserProfileNotFoundException()
        if (record.allMembershipsWithdrawn) throw UserProfileNotFoundException()
        val today = LocalDate.ofInstant(clock.instant(), SEOUL)
        val candidates = record.memberships.filter { it.status != MembershipStatus.WITHDRAWN }
        val active = candidates.filter { today >= it.activityStartedAt && today <= it.activityEndedAt }
        if (active.size > 1) throw UserProfileGenerationConflictException()
        val selected = active.singleOrNull() ?: candidates.maxWithOrNull(
            compareBy<UserProfileMembership> { it.generationNumber }.thenBy { it.generationId },
        )
        return UserProfileView(
            userId = record.userId,
            name = record.name,
            membershipStatus = selected?.status,
            generationId = selected?.generationId,
            generationNumber = selected?.generationNumber,
            position = selected?.position,
            team = selected?.team,
        )
    }

    private companion object {
        val SEOUL: ZoneId = ZoneId.of("Asia/Seoul")
    }
}
