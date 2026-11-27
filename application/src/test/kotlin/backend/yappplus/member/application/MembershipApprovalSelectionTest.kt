package backend.yappplus.member.application

import backend.yappplus.user.MemberRole
import backend.yappplus.user.MembershipEntryRole
import backend.yappplus.user.MembershipStatus
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

class MembershipApprovalSelectionTest : FunSpec({
    test("다섯 승인 선택은 기존 진입 역할과 최종 기수 상태로 명확히 변환된다") {
        MembershipApprovalSelection.STAFF.memberRole shouldBe MemberRole.STAFF
        MembershipApprovalSelection.STAFF.joinedAs shouldBe MembershipEntryRole.STAFF
        MembershipApprovalSelection.STAFF.finalStatus shouldBe MembershipStatus.STAFF
        MembershipApprovalSelection.PLAYER.memberRole shouldBe MemberRole.PLAYER
        MembershipApprovalSelection.PLAYER.joinedAs shouldBe MembershipEntryRole.PLAYER
        MembershipApprovalSelection.OB.memberRole shouldBe MemberRole.OB
        MembershipApprovalSelection.OB.joinedAs shouldBe MembershipEntryRole.OB
        MembershipApprovalSelection.COMPLETED_MEMBER.memberRole shouldBe MemberRole.PLAYER
        MembershipApprovalSelection.COMPLETED_MEMBER.finalStatus shouldBe MembershipStatus.COMPLETED_MEMBER
        MembershipApprovalSelection.DEFERRED.joinedAs shouldBe MembershipEntryRole.PLAYER
        MembershipApprovalSelection.DEFERRED.finalStatus shouldBe MembershipStatus.DEFERRED
    }
})
