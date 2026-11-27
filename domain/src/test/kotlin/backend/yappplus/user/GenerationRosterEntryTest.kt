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
        `when`("이름·직군·역할을 정정하면") {
            then("새 값이 반영되고 동일한 정정은 변경 없음으로 판정된다") {
                val roster = aRosterEntry()
                roster.correct("수정된 이름", Position.DESIGN, GenerationRosterRole.DEFERRED) shouldBe true
                roster.name shouldBe "수정된 이름"
                roster.position shouldBe Position.DESIGN
                roster.role shouldBe GenerationRosterRole.DEFERRED
                roster.correct("수정된 이름", Position.DESIGN, GenerationRosterRole.DEFERRED) shouldBe false
            }
        }
        `when`("매칭된 명단을 정정하면") {
            then("매칭 상태를 보존하고 정정을 거절한다") {
                val roster = aRosterEntry()
                roster.markMatched(changedAt)
                shouldThrow<IllegalArgumentException> {
                    roster.correct("수정된 이름", Position.DESIGN, GenerationRosterRole.OB)
                }
            }
        }
    }
})

private fun aRosterEntry() = GenerationRosterEntry(
    generationId = GenerationId(29),
    name = "플레이어",
    phoneNumber = PhoneNumber("+821012345678"),
    position = Position.PM,
    role = GenerationRosterRole.PLAYER,
    registeredByStaffId = StaffId(2),
)
