package backend.yappplus.team

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

class TeamTest : FunSpec({
    test("팀명은 공백만으로 생성할 수 없다") {
        shouldThrow<IllegalArgumentException> { Team(generationId = 1, name = " ", serviceName = null) }
    }

    test("활성 팀은 이름과 서비스명을 수정할 수 있다") {
        val team = Team(generationId = 1, name = "기존 팀", serviceName = null)
        team.rename("새 팀", "서비스")
        team.name shouldBe "새 팀"
        team.serviceName shouldBe "서비스"
    }
})
