package backend.yappplus.gathering

import backend.yappplus.user.UserId
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.matchers.shouldBe
import java.time.Instant

class GatheringTest : BehaviorSpec({
    val closesAt = Instant.parse("2026-12-19T06:00:00Z")
    val gathering = Gathering(
        id = 1,
        definition = GatheringDefinition(UserId(1), "책 모임", "함께 읽어요", "thumbnail", 2, closesAt),
        createdAt = closesAt.minusSeconds(3_600),
    )

    given("토요일 오후에 모집이 마감되는 소모임") {
        then("정원에 여유가 있어도 마감 시각 전까지 모집 중이다") {
            gathering.stateAt(closesAt.minusSeconds(1), hasMemberAtClose = false) shouldBe GatheringState.RECRUITING
        }

        then("마감 시 모임장만 있으면 반려되고 추가 멤버가 있으면 활동을 시작한다") {
            gathering.stateAt(closesAt, hasMemberAtClose = false) shouldBe GatheringState.REJECTED
            gathering.stateAt(closesAt, hasMemberAtClose = true) shouldBe GatheringState.ACTIVE
        }

        then("한국 시간 기준 14주차가 끝나는 월요일 0시에 종료된다") {
            val nextMonday = Instant.parse("2027-03-21T15:00:00Z")
            gathering.stateAt(nextMonday.minusSeconds(1), hasMemberAtClose = true) shouldBe GatheringState.ACTIVE
            gathering.stateAt(nextMonday, hasMemberAtClose = true) shouldBe GatheringState.ENDED
            gathering.lastActivityWeekAt(nextMonday) shouldBe GatheringWeek(14)
        }

        then("COM-03에 따라 월요일 0시 조기 종료는 직전 주차까지만 활동에 포함한다") {
            val endedAt = Instant.parse("2026-12-20T15:00:00Z")
            val endedGathering = gathering.copy(activityEndedAt = endedAt)
            endedGathering.stateAt(endedAt.minusNanos(1), hasMemberAtClose = true) shouldBe GatheringState.ACTIVE
            endedGathering.stateAt(endedAt, hasMemberAtClose = true) shouldBe GatheringState.ENDED
            endedGathering.lastActivityWeekAt(endedAt.plusSeconds(60)) shouldBe GatheringWeek(1)
            gathering.lastActivityWeekAt(endedAt) shouldBe GatheringWeek(2)
        }

        then("COM-03의 활동 중 모집 마감 하한은 서울 월요일 자정에 한 주 이동한다") {
            val nextMonday = Instant.parse("2027-03-21T15:00:00Z")
            Gathering.earliestActiveRecruitmentClosingAt(nextMonday.minusNanos(1_000)) shouldBe
                Instant.parse("2026-12-13T15:00:00Z")
            Gathering.earliestActiveRecruitmentClosingAt(nextMonday) shouldBe
                Instant.parse("2026-12-20T15:00:00Z")
        }
    }
})
