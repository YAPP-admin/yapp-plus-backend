package backend.yappplus.attendance.application

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.matchers.shouldBe
import java.nio.charset.StandardCharsets
import java.time.Instant
import java.util.Base64

class AdminAttendanceDetailUseCasesTest : BehaviorSpec({
    given("동일 발생 시각의 사건이 21건 있는 세션") {
        val at = Instant.parse("2026-11-25T01:00:00Z")
        val summary = AttendanceDetailSummary(7, "회원", null, null, null, false, null)
        val received = mutableListOf<AttendanceDetailCursor?>()
        val port = object : AdminAttendanceDetailQueryPort {
            override fun find(generationId: Long, sessionId: Long, membershipId: Long,
                              cursor: AttendanceDetailCursor?, limit: Int): AttendanceDetailSnapshot {
                received += cursor
                return AttendanceDetailSnapshot(summary, (21L downTo 1L)
                    .filter { cursor == null || it < cursor.eventId }
                    .take(limit).map { AttendanceDetailEvent(it, AttendanceDetailEventType.CODE_CHECK_IN, at, false) })
            }
        }
        val service = AdminAttendanceDetailService(port)

        `when`("첫 20건을 받은 뒤 같은 범위의 커서로 다시 조회하면") {
            val first = service.get(2, 3, 7, null)
            val second = service.get(2, 3, 7, first.nextCursor)
            then("20번째 사건 다음부터 반환하고 커서의 범위와 정렬 키를 보존한다") {
                first.items.size shouldBe 20
                first.items.first().eventId shouldBe 21L
                first.items.last().eventId shouldBe 2L
                second.items.map { it.eventId } shouldBe listOf(1L)
                second.nextCursor shouldBe null
                received.last() shouldBe AttendanceDetailCursor(at, 2)
            }
            then("다른 기수에 커서를 재사용하면 조회 전에 거절한다") {
                shouldThrow<InvalidAttendanceDetailCursorException> { service.get(4, 3, 7, first.nextCursor) }
                received.size shouldBe 2
            }
        }
    }

    given("DB가 지원할 계획 범위를 벗어난 커서") {
        val service = AdminAttendanceDetailService(object : AdminAttendanceDetailQueryPort {
            override fun find(generationId: Long, sessionId: Long, membershipId: Long,
                              cursor: AttendanceDetailCursor?, limit: Int): AttendanceDetailSnapshot =
                error("잘못된 커서로 DB를 호출하면 안 된다")
        })
        fun raw(value: String): String = Base64.getUrlEncoder().withoutPadding().encodeToString(value.toByteArray(StandardCharsets.UTF_8))
        then("서기 10000년·비정규 ID·과도한 길이를 모두 400용 오류로 거절한다") {
            listOf(raw("v1|2|3|7|+10000-01-01T00:00:00Z|1"),
                raw("v1|02|3|7|2026-11-25T01:00:00Z|1"), "a".repeat(513)).forEach {
                shouldThrow<InvalidAttendanceDetailCursorException> { service.get(2, 3, 7, it) }
            }
        }
    }
})
