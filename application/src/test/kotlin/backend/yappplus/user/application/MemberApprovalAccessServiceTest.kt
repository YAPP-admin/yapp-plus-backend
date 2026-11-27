package backend.yappplus.user.application

import backend.yappplus.user.MemberReviewStatus
import backend.yappplus.user.UserId
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.BehaviorSpec

class MemberApprovalAccessServiceTest : BehaviorSpec({
    given("기기 등록·해제 전용 심사 상태 검사") {
        listOf(MemberReviewStatus.APPROVED, MemberReviewStatus.PENDING).forEach { state ->
            then("$state 상태는 기기 관리만 허용한다") { MemberApprovalAccessService { state }.requireApprovedOrPendingForDevice(UserId(1)) }
        }
        listOf(MemberReviewStatus.REJECTED, null).forEach { state ->
            then("$state 상태는 기기 관리도 허용하지 않는다") { shouldThrow<MemberApprovalRequiredException> { MemberApprovalAccessService { state }.requireApprovedOrPendingForDevice(UserId(1)) } }
        }
    }
    given("현재 Member 심사 상태") {
        then("APPROVED만 업무 접근을 허용한다") {
            MemberApprovalAccessService { MemberReviewStatus.APPROVED }.requireApproved(UserId(1))
        }
        listOf(MemberReviewStatus.PENDING, MemberReviewStatus.REJECTED, null).forEach { state ->
            then("$state 상태는 승인으로 추정하지 않는다") {
                shouldThrow<MemberApprovalRequiredException> { MemberApprovalAccessService { state }.requireApproved(UserId(1)) }
            }
        }
        then("저장소 확인 실패를 승인 거절로 숨기지 않는다") {
            shouldThrow<MemberApprovalCheckUnavailableException> {
                MemberApprovalAccessService { throw MemberApprovalCheckUnavailableException() }.requireApproved(UserId(1))
            }
        }
    }
})
