package backend.yappplus.member.application

import java.time.Clock
import java.time.Instant

data class GrantGenerationStaffCommand(
    val userId: Long,
    val generationId: Long,
)

data class GenerationStaffView(
    val id: Long,
    val userId: Long,
    val generationId: Long,
    val grantedAt: Instant,
    val revokedAt: Instant?,
)

interface GenerationStaffManagementPort {
    fun grant(command: GrantGenerationStaffCommand, grantedByUserId: Long, now: Instant): GenerationStaffView
    fun revoke(userId: Long, generationId: Long, revokedByUserId: Long, now: Instant): GenerationStaffView
}

class GenerationStaffManagementService(
    private val port: GenerationStaffManagementPort,
    private val clock: Clock,
) {
    fun grant(command: GrantGenerationStaffCommand, grantedByUserId: Long): GenerationStaffView {
        require(command.userId > 0) { "userId must be positive." }
        require(command.generationId > 0) { "generationId must be positive." }
        return port.grant(command, grantedByUserId, clock.instant())
    }

    fun revoke(userId: Long, generationId: Long, revokedByUserId: Long): GenerationStaffView {
        require(userId > 0 && generationId > 0) { "userId and generationId must be positive." }
        return port.revoke(userId, generationId, revokedByUserId, clock.instant())
    }
}
