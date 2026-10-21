package backend.yappplus.user

import backend.yappplus.staff.StaffId
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.matchers.shouldBe
import java.time.Instant

class GenerationRosterEntryTest : BehaviorSpec({
    val changedAt = Instant.parse("2026-10-13T01:00:00Z")

    given("사용 가능한 사전 명단") {
        `when`("가입 신청과 매칭하면") {
            then("매칭 상태와 시각이 기록된다") {
                val roster = aRosterEntry()

                roster.markMatched(changedAt)

                roster.status shouldBe GenerationRosterEntryStatus.MATCHED
                roster.matchedAt shouldBe changedAt
            }
        }

        `when`("취소 후 다시 매칭하면") {
            then("사용 가능한 명단이 아니므로 실패한다") {
                val roster = aRosterEntry()
                roster.cancel(changedAt)

                shouldThrow<IllegalArgumentException> {
                    roster.markMatched(changedAt.plusSeconds(60))
                }
            }
        }
    }
})

private fun aRosterEntry() = GenerationRosterEntry(
    generationId = GenerationId(29),
    name = "플레이어",
    phoneNumber = PhoneNumber("+821012345678"),
    registeredByStaffId = StaffId(2),
)
