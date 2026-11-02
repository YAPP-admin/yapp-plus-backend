package backend.yappplus.user.application

import backend.yappplus.user.GenerationRosterRole
import backend.yappplus.user.Position
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.matchers.shouldBe
import java.time.Instant

internal class GenerationRosterListServiceTest : BehaviorSpec({
    given("같은 등록 시각의 AVAILABLE 명단 21건") {
        val createdAt = Instant.parse("2026-11-01T10:00:00.123456Z")
        val records = (21L downTo 1L).map { id ->
            GenerationRosterListRecord(
                GenerationRosterListItem(id, "회원$id", "+821000000000", 29, Position.SERVER, GenerationRosterRole.PLAYER),
                createdAt,
            )
        }
        val service = GenerationRosterListService(GenerationRosterListPort { _, cursor, limit ->
            records.filter { cursor == null || it.item.rosterEntryId < cursor.rosterEntryId }.take(limit)
        })

        `when`("첫 페이지와 다음 커서를 조회하면") {
            then("20건과 남은 한 건을 중복 없이 반환한다") {
                val first = service.list(29, null)
                first.items.map { it.rosterEntryId } shouldBe (21L downTo 2L).toList()
                val second = service.list(29, first.nextCursor)
                second.items.map { it.rosterEntryId } shouldBe listOf(1L)
                second.nextCursor shouldBe null
            }
        }

        `when`("다른 기수의 커서를 사용하면") {
            then("입력 오류로 거절한다") {
                val cursor = service.list(29, null).nextCursor
                shouldThrow<InvalidGenerationRosterListRequestException> { service.list(30, cursor) }
            }
        }
    }

    given("잘못된 조회 입력") {
        val service = GenerationRosterListService(GenerationRosterListPort { _, _, _ -> emptyList() })
        `when`("기수와 커서가 유효하지 않으면") {
            then("조회 port 전에 입력 오류로 거절한다") {
                shouldThrow<InvalidGenerationRosterListRequestException> { service.list(0, null) }
                listOf("", " ", "invalid", "x".repeat(201)).forEach { cursor ->
                    shouldThrow<InvalidGenerationRosterListRequestException> { service.list(29, cursor) }
                }
            }
        }
    }
})
