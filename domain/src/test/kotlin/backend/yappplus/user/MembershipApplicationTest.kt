package backend.yappplus.user

import backend.yappplus.staff.StaffId
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.matchers.shouldBe
import java.time.Instant

class MembershipApplicationTest : BehaviorSpec({
    val submittedAt = Instant.parse("2026-10-13T01:00:00Z")
    val reviewedAt = submittedAt.plusSeconds(60)

    given("가입 대기 신청과 검증된 STAFF 사용자") {
        `when`("플레이어 멤버십으로 승인하면") {
            then("승인 결과가 기록된다") {
                val application = anApplication(submittedAt)
                val playerMembership = persistedPlayerMembership()
                val reviewerStaffId = StaffId(2)

                application.approveAsPlayer(playerMembership, reviewerStaffId, reviewedAt)

                application.status shouldBe MembershipApplicationStatus.APPROVED
                application.approvedMembershipId shouldBe playerMembership.id
                application.reviewedByStaffId shouldBe reviewerStaffId
            }
        }

        `when`("수료 회원 멤버십으로 승인하면") {
            then("가입 승인은 플레이어 멤버십만 만들 수 있으므로 거부한다") {
                val application = anApplication(submittedAt)

                shouldThrow<IllegalArgumentException> {
                    application.approveAsPlayer(persistedObMembership(), StaffId(2), reviewedAt)
                }
            }
        }
    }

    given("가입 대기 신청") {
        `when`("운영진이 사유와 함께 거절하면") {
            then("거절 결과가 기록된다") {
                val application = anApplication(submittedAt)
                val reviewerStaffId = StaffId(2)

                application.reject("명단과 정보 불일치", reviewerStaffId, reviewedAt)

                application.status shouldBe MembershipApplicationStatus.REJECTED
                application.rejectionReason shouldBe "명단과 정보 불일치"
            }
        }
    }
})

private fun anApplication(submittedAt: Instant) = MembershipApplication(
    userId = UserId(1),
    generationId = GenerationId(29),
    rosterEntryId = GenerationRosterEntryId(1),
    appliedName = "플레이어",
    appliedPhoneNumber = PhoneNumber("+821012345678"),
    submittedAt = submittedAt,
)

private fun persistedPlayerMembership(id: MembershipId = MembershipId(10)) = Membership(
    id = id,
    userId = UserId(1),
    generationId = GenerationId(29),
    joinedAs = MembershipEntryRole.PLAYER,
    status = MembershipStatus.PLAYER,
    joinedAt = Instant.parse("2026-10-13T01:01:00Z"),
)

private fun persistedObMembership() = Membership(
    id = MembershipId(20),
    userId = UserId(2),
    generationId = GenerationId(29),
    joinedAs = MembershipEntryRole.OB,
    status = MembershipStatus.OB,
    joinedAt = Instant.parse("2026-10-01T00:00:00Z"),
)
