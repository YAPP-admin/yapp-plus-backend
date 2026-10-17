package backend.yappplus.user

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.matchers.shouldBe
import java.time.Instant

class GenerationStaffTest : BehaviorSpec({
    val grantedAt = Instant.parse("2026-10-01T00:00:00Z")

    given("기수별 STAFF 배정") {
        `when`("회수하면") {
            then("회수 주체와 시각을 기록하고 이후 활성 상태가 아니다") {
                val staff = GenerationStaff(
                    userId = UserId(1),
                    generationId = 29,
                    grantedAt = grantedAt,
                    grantedByUserId = UserId(99),
                )
                val revokedAt = grantedAt.plusSeconds(60)

                staff.revoke(UserId(99), revokedAt)

                staff.revokedByUserId shouldBe UserId(99)
                staff.revokedAt shouldBe revokedAt
                staff.isActiveAt(revokedAt) shouldBe false
            }
        }

        `when`("부여 시각보다 이른 시각으로 회수하면") {
            then("실패한다") {
                val staff = GenerationStaff(
                    userId = UserId(1),
                    generationId = 29,
                    grantedAt = grantedAt,
                    grantedByUserId = UserId(99),
                )

                shouldThrow<IllegalArgumentException> {
                    staff.revoke(UserId(99), grantedAt.minusSeconds(1))
                }
            }
        }
    }
})
