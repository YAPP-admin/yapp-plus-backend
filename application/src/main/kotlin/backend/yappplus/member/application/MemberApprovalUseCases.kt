package backend.yappplus.member.application

import backend.yappplus.user.MemberRejectionReason
import backend.yappplus.user.MemberId
import backend.yappplus.user.MemberReviewStatus
import backend.yappplus.user.MemberRole
import backend.yappplus.user.GenerationRosterRole
import backend.yappplus.user.MembershipEntryRole
import backend.yappplus.user.MembershipStatus
import backend.yappplus.user.Position
import java.time.Clock
import java.time.Instant
import java.util.Base64

data class PendingMemberView(
    val memberId: Long,
    val userId: Long,
    val name: String,
    val phoneNumber: String,
    val signedUpAt: Instant,
    val reviewStatus: MemberReviewStatus,
)

data class MemberListCursor(val createdAt: Instant, val memberId: Long) {
    fun encode(status: MemberReviewStatus?): String {
        val value = "v1|${status?.name ?: "BOTH"}|${createdAt.epochSecond}|${createdAt.nano}|$memberId"
        return Base64.getUrlEncoder().withoutPadding().encodeToString(value.toByteArray(Charsets.UTF_8))
    }
}

data class PendingMemberPage(
    val items: List<PendingMemberView>,
    val nextCursor: String?,
)

data class MemberDetailView(
    val memberId: Long,
    val userId: Long,
    val name: String?,
    val phoneNumber: String?,
    val accountDeleted: Boolean = false,
    val signedUpAt: Instant,
    val reviewStatus: MemberReviewStatus,
    val role: MemberRole?,
    val memberships: List<MemberMembershipView>,
    val rejectionReason: String?,
)

data class MemberMembershipView(
    val generationId: Long,
    val joinedAs: MembershipEntryRole,
    val status: MembershipStatus,
    val position: Position?,
)

data class RosterCandidateView(
    val rosterEntryId: Long,
    val name: String,
    val phoneNumber: String,
    val generationId: Long,
    val position: Position?,
    val role: GenerationRosterRole? = null,
)

enum class MemberApprovalType {
    ROSTER,
    MANUAL,
}

data class ApproveMemberCommand(
    val memberId: MemberId,
    val approvalType: MemberApprovalType,
    val role: MemberRole,
    val position: Position?,
    val phoneNumber: String?,
    val generationId: Long?,
    val rosterEntryId: Long?,
    val selectedMembershipStatus: MembershipStatus? = null,
)

data class RejectMemberCommand(
    val memberId: MemberId,
    val reason: String,
)

interface MemberApprovalPort {
    fun findPending(pageSize: Int, status: MemberReviewStatus?, cursor: MemberListCursor?): PendingMemberPage
    fun findCursorAnchor(memberId: Long): MemberListCursor?
    fun findDetail(memberId: MemberId): MemberDetailView?
    fun findRosterCandidates(memberId: MemberId, generationId: Long): List<RosterCandidateView>
    fun approve(command: ApproveMemberCommand, reviewerStaffId: Long, now: Instant): MemberDetailView
    fun reject(command: RejectMemberCommand, reviewerStaffId: Long, now: Instant): MemberDetailView
}

class MemberApprovalService(
    private val port: MemberApprovalPort,
    private val clock: Clock,
) {
    fun findPending(pageSize: Int, cursor: String?, reviewStatus: String? = null): PendingMemberPage {
        require(pageSize in 1..100) { "pageSize must be between 1 and 100." }
        val status = when (reviewStatus) {
            null -> null
            "PENDING" -> MemberReviewStatus.PENDING
            "REJECTED" -> MemberReviewStatus.REJECTED
            else -> throw InvalidMemberApprovalException("reviewStatus must be PENDING or REJECTED.")
        }
        val pageCursor = cursor?.let { decodeCursor(it, status) }
        return port.findPending(pageSize, status, pageCursor)
    }

    private fun decodeCursor(raw: String, status: MemberReviewStatus?): MemberListCursor {
        if (raw.length > 256 || raw.isEmpty()) throw InvalidMemberApprovalException("Invalid member cursor.")
        if (raw.all(Char::isDigit)) {
            val id = raw.toLongOrNull()?.takeIf { it > 0 }
                ?: throw InvalidMemberApprovalException("Invalid member cursor.")
            return port.findCursorAnchor(id) ?: throw InvalidMemberApprovalException("Member cursor anchor was not found.")
        }
        if (!raw.all { (it.isLetterOrDigit() && it.code < 128) || it == '-' || it == '_' }) {
            throw InvalidMemberApprovalException("Invalid member cursor.")
        }
        try {
            val decoded = String(Base64.getUrlDecoder().decode(raw), Charsets.UTF_8).split('|')
            if (decoded.size != 5 || decoded[0] != "v1" || decoded[1] != (status?.name ?: "BOTH")) {
                throw InvalidMemberApprovalException("Invalid member cursor.")
            }
            val seconds = decoded[2].toLong()
            val nanos = decoded[3].toLong()
            val id = decoded[4].toLong()
            if (seconds < 0 || seconds > MAX_CURSOR_EPOCH_SECOND || nanos !in 0..999_999_999 || id <= 0) {
                throw InvalidMemberApprovalException("Invalid member cursor.")
            }
            val result = MemberListCursor(Instant.ofEpochSecond(seconds, nanos), id)
            if (result.encode(status) != raw) throw InvalidMemberApprovalException("Invalid member cursor.")
            return result
        } catch (exception: RuntimeException) {
            throw InvalidMemberApprovalException("Invalid member cursor.")
        }
    }

    fun findDetail(memberId: Long): MemberDetailView =
        port.findDetail(MemberId(memberId)) ?: throw MemberNotFoundException(memberId)

    fun findRosterCandidates(memberId: Long, generationId: Long): List<RosterCandidateView> {
        require(generationId > 0) { "generationId must be positive." }
        if (findDetail(memberId).accountDeleted) throw MemberNotFoundException(memberId)
        return port.findRosterCandidates(MemberId(memberId), generationId)
    }

    fun approve(command: ApproveMemberCommand, reviewerStaffId: Long): MemberDetailView =
        port.approve(command, reviewerStaffId, clock.instant())

    fun reject(command: RejectMemberCommand, reviewerStaffId: Long): MemberDetailView =
        port.reject(command.copy(reason = MemberRejectionReason.of(command.reason).value), reviewerStaffId, clock.instant())
}

class MemberNotFoundException(memberId: Long) : RuntimeException("Member was not found: $memberId")
class MemberConflictException(message: String) : RuntimeException(message)
class InvalidMemberApprovalException(message: String) : RuntimeException(message)
class MemberApprovalQueryUnavailableException : RuntimeException("Membership approval list is unavailable.")

private val MAX_CURSOR_EPOCH_SECOND = Instant.parse("9999-12-31T23:59:59Z").epochSecond
