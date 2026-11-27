package backend.yappplus.user.application

import backend.yappplus.user.GenerationRosterRole
import backend.yappplus.user.Position
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe

class GenerationRosterRegistrationServiceTest : BehaviorSpec({
    val validInput = GenerationRosterInput("row-1", 29, " 홍길동 ", "010-1234-5678", "SERVER", "PLAYER")

    given("유효한 기수 명단 등록 요청") {
        `when`("한 행을 등록하면") {
            then("이름과 전화번호를 정규화해 한 번에 저장한다") {
                var saved: GenerationRosterBatch? = null
                val service = GenerationRosterRegistrationService { batch ->
                    saved = batch
                    GenerationRosterRegistrationResult(7, 29, listOf(GenerationRosterRowResult("row-1", 3, GenerationRosterAction.CREATED)))
                }

                val result = service.register(RegisterGenerationRosterCommand(29, 29, listOf(validInput), 2))

                val row = requireNotNull(saved).rows.single()
                row.name shouldBe "홍길동"
                row.phoneNumber.value shouldBe "+821012345678"
                row.position shouldBe Position.SERVER
                row.role shouldBe GenerationRosterRole.PLAYER
                result.createdCount shouldBe 1
            }
        }
    }

    given("여러 오류가 있는 기수 명단 등록 요청") {
        `when`("전화번호가 중복되고 다른 행의 역할이 누락되면") {
            then("모든 행 오류를 반환하고 저장하지 않는다") {
                var invoked = false
                val service = GenerationRosterRegistrationService { _ ->
                    invoked = true
                    error("저장 포트가 호출되면 안 된다")
                }
                val invalid = validInput.copy(clientRowId = "row-2", role = null)

                val exception = shouldThrow<InvalidGenerationRosterException> {
                    service.register(RegisterGenerationRosterCommand(29, 29, listOf(validInput, invalid), 2))
                }

                exception.errors.map { it.rowIndex to it.field }.shouldContainExactly(1 to "phoneNumber", 1 to "role")
                invoked shouldBe false
            }
        }
        `when`("상위 기수와 행 기수가 일치하지 않으면") {
            then("불일치한 위치를 모두 알려준다") {
                val service = GenerationRosterRegistrationService { _ -> error("저장 포트가 호출되면 안 된다") }

                val exception = shouldThrow<InvalidGenerationRosterException> {
                    service.register(RegisterGenerationRosterCommand(29, 30, listOf(validInput.copy(generationId = 30)), 2))
                }

                exception.errors.map { it.rowIndex to it.field }.shouldContainExactly(null to "generationId", 0 to "generationId")
            }
        }
    }
})
