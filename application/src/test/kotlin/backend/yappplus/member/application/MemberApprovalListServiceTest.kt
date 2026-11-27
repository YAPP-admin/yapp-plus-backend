package backend.yappplus.member.application

import backend.yappplus.user.MemberId
import backend.yappplus.user.MemberReviewStatus
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.matchers.shouldBe
import java.time.Clock
import java.time.Instant

class MemberApprovalListServiceTest : BehaviorSpec({
    val anchor = MemberListCursor(Instant.parse("2026-10-01T00:00:00.123456Z"), 7)
    val port = object : MemberApprovalPort {
        var receivedStatus: MemberReviewStatus? = null
        var receivedCursor: MemberListCursor? = null
        override fun findPending(pageSize: Int, status: MemberReviewStatus?, cursor: MemberListCursor?): PendingMemberPage {
            receivedStatus = status
            receivedCursor = cursor
            return PendingMemberPage(emptyList(), null)
        }
        override fun findCursorAnchor(memberId: Long): MemberListCursor? = anchor.takeIf { memberId == 7L }
        override fun findDetail(memberId: MemberId): MemberDetailView? = null
        override fun findRosterCandidates(memberId: MemberId, generationId: Long): List<RosterCandidateView> = emptyList()
        override fun approve(command: ApproveMemberCommand, reviewerStaffId: Long, now: Instant): MemberDetailView = error("unused")
        override fun reject(command: RejectMemberCommand, reviewerStaffId: Long, now: Instant): MemberDetailView = error("unused")
    }
    val service = MemberApprovalService(port, Clock.systemUTC())

    given("상태별 가입 심사 목록") {
        then("복합 cursor의 시각 정밀도를 보존하고 필터와 결합한다") {
            service.findPending(50, anchor.encode(MemberReviewStatus.REJECTED), "REJECTED")
            port.receivedCursor shouldBe anchor
            port.receivedStatus shouldBe MemberReviewStatus.REJECTED
        }
        then("기존 숫자 cursor는 anchor의 실제 가입 시각을 사용한다") {
            service.findPending(50, "7")
            port.receivedCursor shouldBe anchor
        }
        then("필터 변경과 잘못된 입력은 거부한다") {
            shouldThrow<InvalidMemberApprovalException> { service.findPending(50, anchor.encode(null), "PENDING") }
            shouldThrow<InvalidMemberApprovalException> { service.findPending(50, null, "APPROVED") }
            shouldThrow<InvalidMemberApprovalException> { service.findPending(50, "9") }
            shouldThrow<InvalidMemberApprovalException> { service.findPending(50, "x".repeat(257)) }
            shouldThrow<InvalidMemberApprovalException> { service.findPending(50, MemberListCursor(Instant.MAX, 7).encode(null)) }
            shouldThrow<InvalidMemberApprovalException> { service.findPending(50, MemberListCursor(Instant.EPOCH.minusSeconds(1), 7).encode(null)) }
            shouldThrow<IllegalArgumentException> { service.findPending(101, null) }
        }
    }
})
