package backend.yappplus.session

import backend.yappplus.user.GenerationId
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import java.time.Instant
import java.math.BigDecimal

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

    test("기존 REGULAR 장소는 새 주소와 좌표가 모두 null이어도 복원한다") {
        val location = SessionLocation("기존 장소", "https://example.com/location")
        location.roadAddress shouldBe null
        location.latitude shouldBe null
        location.longitude shouldBe null
        location.detailAddress shouldBe null
    }

    test("도로명주소와 좌표가 일부만 있거나 상세주소만 있으면 거절한다") {
        shouldThrow<IllegalArgumentException> { SessionLocation("장소", roadAddress = "주소") }
        shouldThrow<IllegalArgumentException> { SessionLocation("장소", detailAddress = "2층") }
        shouldThrow<IllegalArgumentException> {
            SessionLocation("장소", roadAddress = " ", latitude = BigDecimal.ZERO, longitude = BigDecimal.ZERO)
        }
    }

    test("위도와 경도 원값이 유효 범위를 벗어나면 거절한다") {
        shouldThrow<IllegalArgumentException> {
            SessionLocation("장소", roadAddress = "주소", latitude = BigDecimal("90.000000001"), longitude = BigDecimal.ZERO)
        }
        shouldThrow<IllegalArgumentException> {
            SessionLocation("장소", roadAddress = "주소", latitude = BigDecimal.ZERO, longitude = BigDecimal("180.000000001"))
        }
        SessionLocation("장소", roadAddress = "주소", latitude = BigDecimal("-90"), longitude = BigDecimal("180"))
    }
})
