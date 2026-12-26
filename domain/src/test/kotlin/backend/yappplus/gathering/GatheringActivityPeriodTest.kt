package backend.yappplus.gathering

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.matchers.shouldBe
import java.time.LocalDate

class GatheringActivityPeriodTest : BehaviorSpec({
    given("월요일에 모집이 마감된 소모임") {
        val monday = LocalDate.of(2026, 12, 14)
        val period = GatheringActivityPeriod(monday)

        `when`("마감일 전후와 다음 월요일을 조회하면") {
            then("마감 전에는 활동 주차가 없고 마감일부터 일요일까지는 1주차다") {
                period.weekOn(monday.minusDays(1)) shouldBe null
                period.weekOn(monday) shouldBe GatheringWeek(1)
                period.weekOn(monday.plusDays(6)) shouldBe GatheringWeek(1)
                period.weekOn(monday.plusWeeks(1)) shouldBe GatheringWeek(2)
            }
        }
    }

    given("토요일에 모집이 마감된 소모임") {
        val saturday = LocalDate.of(2026, 12, 19)
        val period = GatheringActivityPeriod(saturday)

        `when`("마감일과 활동 기간 종료 경계를 조회하면") {
            then("첫 토요일과 일요일은 1주차이며 14주차 일요일까지 활동한다") {
                period.weekOn(saturday.minusDays(1)) shouldBe null
                period.weekOn(saturday) shouldBe GatheringWeek(1)
                period.weekOn(saturday.plusDays(1)) shouldBe GatheringWeek(1)
                period.weekOn(saturday.plusDays(2)) shouldBe GatheringWeek(2)
                period.endsOn shouldBe LocalDate.of(2027, 3, 21)
                period.weekOn(period.endsOn) shouldBe GatheringWeek(14)
                period.weekOn(period.endsOn.plusDays(1)) shouldBe null
            }
        }

        `when`("COM-03에 따라 활동 인증 주차를 선택하면") {
            then("활동 기간에는 지난 주차와 현재 주차를 선택할 수 있다") {
                val weekTwoMonday = saturday.plusDays(2)
                period.canSelectWeek(GatheringWeek(1), weekTwoMonday) shouldBe true
                period.canSelectWeek(GatheringWeek(2), weekTwoMonday) shouldBe true
                period.canSelectWeek(GatheringWeek(3), weekTwoMonday) shouldBe false
                period.canSelectWeek(GatheringWeek(14), period.endsOn) shouldBe true
                period.canSelectWeek(GatheringWeek(1), saturday.minusDays(1)) shouldBe false
                period.canSelectWeek(GatheringWeek(14), period.endsOn.plusDays(1)) shouldBe false
            }
        }
    }

    given("14주 동안 운영하는 소모임") {
        `when`("활동 주차를 만들면") {
            then("0주차는 거절하고 14주를 넘는 기간도 계산한다") {
                shouldThrow<IllegalArgumentException> { GatheringWeek(0) }
                val monday = LocalDate.of(2026, 12, 14)
                val extended = GatheringActivityPeriod(monday, monday.plusWeeks(18))
                extended.weekOn(monday.plusWeeks(14)) shouldBe GatheringWeek(15)
                extended.weekOn(extended.endsOn) shouldBe GatheringWeek(19)
                extended.weekOn(extended.endsOn.plusDays(1)) shouldBe null
            }
        }
    }
})
