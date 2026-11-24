package backend.yappplus.afterparty

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.matchers.shouldBe
import java.time.Instant

class AfterpartyTest : BehaviorSpec({
    val deadline = Instant.parse("2035-01-02T09:00:00Z")
    val start = deadline.plusSeconds(3600)
    fun definition(title: String = "제목", content: String = "내용") = AfterpartyDefinition(title, content, start, deadline, setOf(AfterpartyInvitationRole.PLAYER))
    given("Afterparty 제목과 내용") {
        `when`("Unicode 코드포인트 경계를 검사하면") {
            then("이모지도 한 글자로 계산하고 최대 길이를 넘기면 거절한다") {
                definition("😀".repeat(50), "😀".repeat(2000)).title.codePointCount(0, 100) shouldBe 50
                definition("가", "나").content shouldBe "나"
                shouldThrow<IllegalArgumentException> { definition("가".repeat(51)) }
                shouldThrow<IllegalArgumentException> { definition(content = "가".repeat(2001)) }
            }
        }
        `when`("공백 또는 저장할 수 없는 문자를 포함하면") {
            then("한 줄 제목과 안전한 본문만 허용한다") {
                listOf("", " ", " 제목", "제목 ", "제\n목", "제\t목", "제\r목", "제\u2028목", "\uD800").forEach {
                    shouldThrow<IllegalArgumentException> { definition(title = it) }
                }
                listOf("", " ", " 내용", "내\u0000용", "\uD800").forEach {
                    shouldThrow<IllegalArgumentException> { definition(content = it) }
                }
                definition(content = "내\r\n용\t😀 !\u0001").content shouldBe "내\r\n용\t😀 !\u0001"
            }
        }
    }
    given("미래 조사 기한과 시작 시각") {
        `when`("정확히 경계 시각에 도달하면") {
            then("마감 시 CLOSED이고 시작 시 ENDED이며 생성은 기한 직전까지만 허용한다") {
                val d = definition()
                d.stateAt(deadline.minusNanos(1)) shouldBe AfterpartyState.OPEN
                d.stateAt(deadline) shouldBe AfterpartyState.CLOSED
                d.stateAt(start.minusNanos(1)) shouldBe AfterpartyState.CLOSED
                d.stateAt(start) shouldBe AfterpartyState.ENDED
                d.requireFuture(deadline.minusNanos(1))
                shouldThrow<IllegalArgumentException> { d.requireFuture(deadline) }
                shouldThrow<IllegalArgumentException> { AfterpartyDefinition("제목", "내용", deadline, deadline, setOf(AfterpartyInvitationRole.PLAYER)) }
                shouldThrow<IllegalArgumentException> { AfterpartyDefinition("제목", "내용", start, deadline, emptySet()) }
            }
        }
    }
})
