package backend.yappplus.post

import backend.yappplus.user.Position
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

class PostAudienceRequestTest : FunSpec({
    test("과제 대상 요청 enum은 ALL을 제외하면 실제 회원 직군과 정확히 일치한다") {
        PostAudiencePosition.entries.filterNot { it == PostAudiencePosition.ALL }.map { it.name }.toSet() shouldBe
            Position.entries.map { it.name }.toSet()
    }
    test("생략과 전체 및 혼합 선택은 실제 전체 직군으로 정규화한다") {
        listOf(emptySet(), setOf(PostAudiencePosition.ALL), setOf(PostAudiencePosition.ALL, PostAudiencePosition.WEB))
            .forEach { positions ->
                PostAudienceRequest(PostAudienceRequestType.POSITION, positions = positions).toDomain() shouldBe
                    AssignmentAudience(Position.entries.toSet())
            }
    }
    test("개별 직군 선택은 요청한 대상만 유지한다") {
        PostAudienceRequest(PostAudienceRequestType.POSITION, positions = setOf(PostAudiencePosition.WEB)).toDomain() shouldBe
            AssignmentAudience(setOf(Position.WEB))
    }
})
