package backend.yappplus.member.application

import backend.yappplus.user.InvalidMemberRejectionReasonException
import backend.yappplus.user.MemberId
import backend.yappplus.user.MemberReviewStatus
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.matchers.shouldBe
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset

class MemberRejectionServiceTest : BehaviorSpec({
    val reviewedAt = Instant.parse("2026-11-24T01:00:00Z")
    val port = RecordingMemberRejectionPort()
    val service = MemberApprovalService(port, Clock.fixed(reviewedAt, ZoneOffset.UTC))

    given("관리자 반려 사유를 전달하는 유스케이스") {
        then("정규화된 사유와 원래 대상 처리자 서버 시각을 저장 경계에 전달한다") {
            port.calls = 0
            service.reject(RejectMemberCommand(MemberId(7), "  첫째\r\n둘째\t😀  "), 9)
            port.command shouldBe RejectMemberCommand(MemberId(7), "첫째\n둘째\t😀")
            port.actor shouldBe 9L
            port.reviewedAt shouldBe reviewedAt
            port.calls shouldBe 1
        }

        then("잘못된 사유는 저장 경계를 호출하지 않는다") {
            listOf(" ", "가".repeat(2001), "사유\u0000", "\ud800").forEach { reason ->
                port.calls = 0
                shouldThrow<InvalidMemberRejectionReasonException> { service.reject(RejectMemberCommand(MemberId(7), reason), 9) }
                port.calls shouldBe 0
            }
        }
    }
})

private class RecordingMemberRejectionPort : MemberApprovalPort {
    var command: RejectMemberCommand? = null
    var actor: Long? = null
    var reviewedAt: Instant? = null
    var calls = 0
    override fun findPending(pageSize: Int, status: MemberReviewStatus?, cursor: MemberListCursor?) = error("unused")
    override fun findCursorAnchor(memberId: Long) = error("unused")
    override fun findDetail(memberId: MemberId) = error("unused")
    override fun findRosterCandidates(memberId: MemberId, generationId: Long) = error("unused")
    override fun approve(command: ApproveMemberCommand, reviewerStaffId: Long, now: Instant) = error("unused")
    override fun reject(command: RejectMemberCommand, reviewerStaffId: Long, now: Instant): MemberDetailView {
        this.command = command
        actor = reviewerStaffId
        reviewedAt = now
        calls++
        return MemberDetailView(command.memberId.value, 1, "테스트", "+821055550000", false, now,
            MemberReviewStatus.REJECTED, null, emptyList(), command.reason)
    }
}
