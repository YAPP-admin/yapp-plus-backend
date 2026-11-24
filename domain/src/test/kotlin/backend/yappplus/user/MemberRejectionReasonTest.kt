package backend.yappplus.user

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

class MemberRejectionReasonTest : FunSpec({
    test("한글과 이모지를 각각 2000 코드포인트까지 허용하고 2001개는 거절한다") {
        listOf("가", "😀").forEach { unit ->
            MemberRejectionReason.of(unit.repeat(2000)).value shouldBe unit.repeat(2000)
            shouldThrow<InvalidMemberRejectionReasonException> { MemberRejectionReason.of(unit.repeat(2001)) }
                .violation shouldBe MemberRejectionReasonViolation.TOO_LONG
        }
    }

    test("원문 길이가 2000을 초과해도 공백과 개행 정규화 후 유효하면 보존한다") {
        val reason = "가".repeat(1998) + "\r\n끝"
        MemberRejectionReason.of("\u2003 $reason \u00a0").value shouldBe "가".repeat(1998) + "\n끝"
        MemberRejectionReason.of(" " + "😀".repeat(2000) + " ").value shouldBe "😀".repeat(2000)
    }

    test("CRLF와 CR을 LF로 바꾸고 내부 탭 특수문자 이모지를 보존한다") {
        MemberRejectionReason.of("  첫째\r\n둘째\r셋째\t!@#$%^&*😀  ").value shouldBe "첫째\n둘째\n셋째\t!@#$%^&*😀"
    }

    test("빈 값과 Unicode 공백만 있는 값은 입력 누락으로 분류한다") {
        listOf("", "  ", "\t\r\n", "\u2003\u00a0").forEach { reason ->
            shouldThrow<InvalidMemberRejectionReasonException> { MemberRejectionReason.of(reason) }
                .violation shouldBe MemberRejectionReasonViolation.EMPTY
        }
    }

    test("LF TAB CR 정규화 외 C0와 C1 제어문자는 앞뒤에서도 거절한다") {
        ((0..31) + (127..159)).filter { it !in listOf(9, 10, 13) }.forEach { point ->
            val control = point.toChar()
            listOf("${control}사유", "사유${control}", "사${control}유").forEach { reason ->
                shouldThrow<InvalidMemberRejectionReasonException> { MemberRejectionReason.of(reason) }
                    .violation shouldBe MemberRejectionReasonViolation.CONTROL_CHARACTER
            }
        }
    }

    test("짝이 맞지 않는 surrogate는 유효하지 않은 Unicode로 분류한다") {
        listOf("\ud800", "\udc00", "\ud800가", "가\udc00").forEach { reason ->
            shouldThrow<InvalidMemberRejectionReasonException> { MemberRejectionReason.of(reason) }
                .violation shouldBe MemberRejectionReasonViolation.INVALID_UNICODE
        }
    }
})
