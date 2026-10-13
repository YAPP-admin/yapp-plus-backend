package backend.yappplus.user

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import java.time.LocalDate

class CohortTest : FunSpec({
    test("활동 종료일은 시작일보다 빠를 수 없다") {
        shouldThrow<IllegalArgumentException> {
            Cohort(
                number = 28,
                name = "28기",
                activityStartedAt = LocalDate.of(2026, 10, 1),
                activityEndedAt = LocalDate.of(2026, 9, 30),
            )
        }
    }
})
