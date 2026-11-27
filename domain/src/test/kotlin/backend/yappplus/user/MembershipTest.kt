package backend.yappplus.user

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.matchers.shouldBe
import java.time.Instant

class MembershipTest : BehaviorSpec({
    val joinedAt = Instant.parse("2026-10-01T00:00:00Z")

    given("PLAYER 멤버십") {
        `when`("수료 후 OB로 전환하면") {
            then("회원 상태만 변경된다") {
                val membership = aMembership(joinedAt = joinedAt)
                val change = membership.promoteToOb(joinedAt.plusSeconds(60))

                change.previousStatus shouldBe MembershipStatus.PLAYER
                change.changedStatus shouldBe MembershipStatus.OB
                membership.status shouldBe MembershipStatus.OB
            }
        }

        `when`("탈퇴한 뒤 다른 상태로 변경하면") {
            then("탈퇴는 최종 상태이므로 실패한다") {
                val membership = aMembership(joinedAt = joinedAt)
                membership.withdraw(joinedAt.plusSeconds(60))

                shouldThrow<IllegalArgumentException> {
                    membership.resumeAsPlayer(joinedAt.plusSeconds(120))
                }
            }
        }
    }

    given("같은 사용자의 서로 다른 기수 멤버십") {
        `when`("기수마다 다른 Position으로 생성하면") {
            val serverMembership = Membership(
                userId = UserId(1),
                generationId = GenerationId(28),
                joinedAs = MembershipEntryRole.PLAYER,
                status = MembershipStatus.PLAYER,
                position = Position.SERVER,
                joinedAt = joinedAt,
            )
            val designMembership = Membership(
                userId = UserId(1),
                generationId = GenerationId(29),
                joinedAs = MembershipEntryRole.PLAYER,
                status = MembershipStatus.PLAYER,
                position = Position.DESIGN,
                joinedAt = joinedAt,
            )

            then("각 Membership이 자신의 Position을 보유한다") {
                serverMembership.position shouldBe Position.SERVER
                designMembership.position shouldBe Position.DESIGN
            }
        }
    }

    given("OB 멤버십") {
        `when`("탈퇴하면") {
            then("탈퇴 상태와 시각이 기록된다") {
                val membership = aMembership(joinedAt = joinedAt)
                membership.promoteToOb(joinedAt.plusSeconds(60))

                membership.withdraw(joinedAt.plusSeconds(120))

                membership.status shouldBe MembershipStatus.WITHDRAWN
                membership.withdrawnAt shouldBe joinedAt.plusSeconds(120)
            }
        }
    }

    given("OB 자격으로 참여하는 멤버십") {
        `when`("Staff가 현재 상태와 Position을 정정하면") {
            then("최초 참여 자격은 OB로 보존하고 수정된 필드를 반환한다") {
                val membership = Membership(userId = UserId(1), generationId = GenerationId(28),
                    joinedAs = MembershipEntryRole.OB, status = MembershipStatus.OB, joinedAt = joinedAt)
                val correction = membership.correct(Position.SERVER, MembershipStatus.PLAYER, joinedAt.plusSeconds(60))
                correction.previousStatus shouldBe MembershipStatus.OB
                correction.previousPosition shouldBe null
                membership.joinedAs shouldBe MembershipEntryRole.OB
                membership.status shouldBe MembershipStatus.PLAYER
                membership.position shouldBe Position.SERVER
            }
        }
    }

    given("탈퇴한 멤버십") {
        `when`("Staff가 현재 상태를 정정하면") {
            then("탈퇴 상태는 복원되지 않는다") {
                val membership = aMembership(joinedAt = joinedAt)
                membership.withdraw(joinedAt.plusSeconds(60))
                shouldThrow<IllegalArgumentException> {
                    membership.correct(null, MembershipStatus.PLAYER, joinedAt.plusSeconds(120))
                }
            }
        }
    }
    given("최초 STAFF로 등록된 소속") {
        then("STAFF에서 PLAYER로 정정해도 최초 역할은 STAFF이고 탈퇴 전이는 가능하다") {
            val membership = Membership(userId = UserId(1), generationId = GenerationId(29),
                joinedAs = MembershipEntryRole.STAFF, status = MembershipStatus.STAFF, joinedAt = joinedAt)
            membership.correct(Position.SERVER, MembershipStatus.PLAYER, joinedAt.plusSeconds(10))
            membership.joinedAs shouldBe MembershipEntryRole.STAFF
            membership.correct(Position.SERVER, MembershipStatus.STAFF, joinedAt.plusSeconds(20))
            membership.withdraw(joinedAt.plusSeconds(30))
            membership.status shouldBe MembershipStatus.WITHDRAWN
            membership.withdrawnAt shouldBe joinedAt.plusSeconds(30)
        }
    }
    given("이전 PLAYER 소속의 STAFF 정정") {
        then("최초 PLAYER 이력은 보존하고 같은 소속의 현재 상태만 STAFF로 교체한다") {
            val membership = aMembership(joinedAt = joinedAt)
            membership.correct(Position.SERVER, MembershipStatus.STAFF, joinedAt.plusSeconds(10))
            membership.joinedAs shouldBe MembershipEntryRole.PLAYER
            membership.status shouldBe MembershipStatus.STAFF
        }
    }

})
