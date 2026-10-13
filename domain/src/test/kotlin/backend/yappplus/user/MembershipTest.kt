package backend.yappplus.user

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.matchers.shouldBe
import java.time.Instant

class MembershipTest : BehaviorSpec({
    val joinedAt = Instant.parse("2026-10-01T00:00:00Z")

    given("PLAYER 멤버십") {
        `when`("운영진 권한을 부여하면") {
            then("OB가 아니므로 실패한다") {
                val membership = aMembership(joinedAt = joinedAt)

                shouldThrow<IllegalArgumentException> {
                    membership.grantAdmin()
                }
            }
        }

        `when`("수료 후 OB가 되고 운영진 권한을 부여하면") {
            then("상태와 운영진 권한이 함께 변경된다") {
                val membership = aMembership(joinedAt = joinedAt)

                val change = membership.changeStatus(MembershipStatus.OB, joinedAt.plusSeconds(60))
                membership.grantAdmin()

                change.previousStatus shouldBe MembershipStatus.PLAYER
                change.changedStatus shouldBe MembershipStatus.OB
                membership.isAdmin shouldBe true
            }
        }

        `when`("탈퇴한 뒤 다른 상태로 변경하면") {
            then("탈퇴는 최종 상태이므로 실패한다") {
                val membership = aMembership(joinedAt = joinedAt)
                membership.changeStatus(MembershipStatus.WITHDRAWN, joinedAt.plusSeconds(60))

                shouldThrow<IllegalArgumentException> {
                    membership.changeStatus(MembershipStatus.PLAYER, joinedAt.plusSeconds(120))
                }
            }
        }
    }

    given("OB 운영진 멤버십") {
        `when`("탈퇴하면") {
            then("운영진 권한이 회수되고 탈퇴 시각이 기록된다") {
                val membership = aMembership(joinedAt = joinedAt)
                membership.changeStatus(MembershipStatus.OB, joinedAt.plusSeconds(60))
                membership.grantAdmin()

                membership.changeStatus(MembershipStatus.WITHDRAWN, joinedAt.plusSeconds(120))

                membership.status shouldBe MembershipStatus.WITHDRAWN
                membership.isAdmin shouldBe false
                membership.withdrawnAt shouldBe joinedAt.plusSeconds(120)
            }
        }
    }

    given("OB 자격으로 참여하는 멤버십") {
        `when`("PLAYER 상태로 생성하면") {
            then("참여 자격과 상태가 일치하지 않아 실패한다") {
                shouldThrow<IllegalArgumentException> {
                    Membership(
                        userId = UserId(1),
                        cohortId = CohortId(28),
                        joinedAs = MembershipEntryRole.OB,
                        status = MembershipStatus.PLAYER,
                        joinedAt = joinedAt,
                    )
                }
            }
        }
    }
})
