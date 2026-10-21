package backend.yappplus.user

import backend.yappplus.staff.StaffId
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.matchers.shouldBe
import java.time.Instant

class MemberTest : BehaviorSpec({
    val reviewedAt = Instant.parse("2026-10-14T00:00:00Z")

    given("PENDING Member") {
        `when`("STAFF가 PLAYER를 승인하면") {
            val member = Member(userId = UserId(1))
            member.approve(MemberRole.PLAYER, StaffId(9), reviewedAt)

            then("승인 상태와 역할을 저장한다") {
                member.reviewStatus shouldBe MemberReviewStatus.APPROVED
                member.role shouldBe MemberRole.PLAYER
            }
        }

        `when`("공백 사유로 거절하면") {
            then("거절을 거부한다") {
                shouldThrow<IllegalArgumentException> {
                    Member(userId = UserId(1)).reject(" ", StaffId(9), reviewedAt)
                }
            }
        }
    }

    given("이미 승인된 Member") {
        `when`("다시 승인하면") {
            val member = Member(userId = UserId(1))
            member.approve(MemberRole.OB, StaffId(9), reviewedAt)

            then("상태 전이를 거부한다") {
                shouldThrow<IllegalArgumentException> {
                    member.approve(MemberRole.PLAYER, StaffId(9), reviewedAt)
                }
            }
        }
    }
})
