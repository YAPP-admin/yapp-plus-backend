package backend.yappplus.post

import backend.yappplus.user.Position
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec

class AudienceTest : FunSpec({
    test("비과제 공지 대상은 네 개 그룹 중 하나를 선택한다") {
        AudienceGroup.entries.forEach { GroupAudience(it) }
    }

    test("과제 공지 대상 포지션은 하나 이상이어야 한다") {
        shouldThrow<IllegalArgumentException> {
            AssignmentAudience(emptySet())
        }
    }

    test("과제 공지는 여러 포지션을 선택할 수 있다") {
        AssignmentAudience(setOf(Position.PM, Position.DESIGN, Position.MOBILE))
    }
})
