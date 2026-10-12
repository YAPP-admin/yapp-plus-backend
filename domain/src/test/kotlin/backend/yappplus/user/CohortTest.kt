package backend.yappplus.user

import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertFailsWith

class CohortTest {
    @Test
    fun `활동 종료일은 시작일보다 빠를 수 없다`() {
        assertFailsWith<IllegalArgumentException> {
            Cohort(
                number = 28,
                name = "28기",
                activityStartedAt = LocalDate.of(2026, 10, 1),
                activityEndedAt = LocalDate.of(2026, 9, 30),
            )
        }
    }
}
