package backend.yappplus.attendance

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

class AttendanceReportReasonTest : FunSpec({
    test("2·30 코드포인트와 30 이모지 및 앞뒤 공백을 원문 그대로 보존한다") {
        listOf("사유", "가".repeat(30), "😀".repeat(30), " 사유 ", "가\n나", "가\u0001").forEach { raw ->
            AttendanceReportReason(raw).value shouldBe raw
        }
    }
    test("1·31 코드포인트와 공백만인 사유를 거절한다") {
        listOf("가", "😀", "가".repeat(31), "😀".repeat(31), "", "  ", "\n\t", "\u00a0\u2003").forEach { raw ->
            shouldThrow<IllegalArgumentException> { AttendanceReportReason(raw) }
        }
    }
    test("NUL과 단독 surrogate는 거절하고 유효한 surrogate 쌍은 허용한다") {
        listOf("가\u0000", "가\uD800", "\uDC00가", "\uD800가", "\uD800\uD800").forEach { raw ->
            shouldThrow<IllegalArgumentException> { AttendanceReportReason(raw) }
        }
        AttendanceReportReason("😀😀").value shouldBe "😀😀"
    }
})
