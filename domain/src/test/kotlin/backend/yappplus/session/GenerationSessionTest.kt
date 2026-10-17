package backend.yappplus.session

import backend.yappplus.user.GenerationId
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import java.time.Instant

class GenerationSessionTest : FunSpec({
    val startsAt = Instant.parse("2026-10-17T05:00:00Z")

    test("세션 종료 시각은 시작 시각보다 늦어야 한다") {
        shouldThrow<IllegalArgumentException> {
            GenerationSession(
                generationId = GenerationId(29),
                name = "정기 세션",
                type = SessionType.REGULAR,
                startsAt = startsAt,
                endsAt = startsAt,
                location = SessionLocation("세션장", "https://example.com/location"),
            )
        }
    }

    test("팀 세션에 장소를 지정할 수 없다") {
        shouldThrow<IllegalArgumentException> {
            GenerationSession(
                generationId = GenerationId(29),
                name = "팀 세션",
                type = SessionType.TEAM,
                startsAt = startsAt,
                endsAt = startsAt.plusSeconds(3_600),
                location = SessionLocation("지정하면 안 되는 장소", "https://example.com/meeting"),
            )
        }
    }

    test("정규 세션은 장소가 필요하다") {
        shouldThrow<IllegalArgumentException> {
            GenerationSession(
                generationId = GenerationId(29),
                name = "정규 세션",
                type = SessionType.REGULAR,
                startsAt = startsAt,
                endsAt = startsAt.plusSeconds(3_600),
                location = null,
            )
        }
    }
})
