package backend.yappplus.impromptu

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime

internal class ImpromptuDraftTest : FunSpec({
    val date = LocalDate.of(2027, 1, 1)
    val valid = ImpromptuDraft(
        "새해 러닝", "5km 달려요", "photo", date, null, date, LocalTime.of(23, 59), 20, null,
    )

    test("COM-04 시간 미정 번개는 같은 한국 날짜의 23시 59분까지 모집할 수 있다") {
        valid.recruitmentDeadline shouldBe Instant.parse("2027-01-01T14:59:00Z")
        shouldThrow<InvalidImpromptuException> {
            valid.copy(recruitmentDeadlineDate = date.plusDays(1), recruitmentDeadlineTime = LocalTime.MIDNIGHT)
        }
    }

    test("COM-04 마감과 시작이 같은 시각은 허용하고 현재 시각과 같은 마감은 거절한다") {
        val scheduled = valid.copy(startsTime = valid.recruitmentDeadlineTime)
        scheduled.requireOpenAt(scheduled.recruitmentDeadline.minusSeconds(1))
        shouldThrow<InvalidImpromptuException> { scheduled.requireOpenAt(scheduled.recruitmentDeadline) }
        shouldThrow<InvalidImpromptuException> { valid.copy(startsTime = LocalTime.of(23, 58)) }
    }

    test("YAP-294 정원 2명과 20명을 허용하고 범위를 벗어나면 거절한다") {
        valid.copy(capacity = 2).capacity shouldBe 2
        valid.capacity shouldBe 20
        shouldThrow<InvalidImpromptuException> { valid.copy(capacity = 1) }
        shouldThrow<InvalidImpromptuException> { valid.copy(capacity = 21) }
    }

    test("COM-04 제목·내용 길이를 문자 단위로 세고 공백 입력을 거절한다") {
        val atLimit = valid.copy(title = "🏃".repeat(30), body = "가".repeat(300))
        shouldThrow<InvalidImpromptuException> { valid.copy(title = atLimit.title + "가") }
        shouldThrow<InvalidImpromptuException> { valid.copy(body = atLimit.body + "가") }
        shouldThrow<InvalidImpromptuException> { valid.copy(title = "  ") }
        shouldThrow<InvalidImpromptuException> { valid.copy(body = "\n") }
    }
})
