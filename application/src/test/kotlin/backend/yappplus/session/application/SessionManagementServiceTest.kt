package backend.yappplus.session.application

import backend.yappplus.session.GenerationSession
import backend.yappplus.session.SessionId
import backend.yappplus.session.SessionType
import backend.yappplus.user.GenerationId
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import java.time.LocalDate
import java.time.LocalTime
import java.math.BigDecimal

class SessionManagementServiceTest : FunSpec({
    test("마감 시각을 그대로 전달하고 유형별 출석 시작 여부와 독립적으로 유지한다") {
        val closedAt=java.time.Instant.parse("2026-11-25T01:02:03.123456Z")
        SessionType.entries.forEach { type ->
            listOf(false,true).forEach { started ->
                listOf(null,closedAt).forEach { at ->
                    val stored=record(type, attendanceCodeIssued=started, hasProcessedAttendance=started,
                        presentCount=if(started)1 else 0,undecidedCount=if(started)0 else 1).let { it.copy(session=it.session.copy(attendanceClosedAt=at)) }
                    val result=SessionManagementService(FakeSessionPort(sessions=listOf(stored)),ImmediateSessionTransactionRunner())
                        .find(SessionListQuery(GenerationId(1))).sessions.single()
                    result.attendanceClosedAt shouldBe at
                    result.attendanceSummary.status shouldBe if(started)SessionAttendanceStatus.STARTED else SessionAttendanceStatus.NOT_STARTED
                }
            }
        }
    }

    test("기수의 전체 세션을 유형별로 필터링하고 출결 요약을 반환한다") {
        val port = FakeSessionPort(
            sessions = listOf(
                record(SessionType.REGULAR, attendanceCodeIssued = false),
                record(SessionType.TEAM, attendanceCodeIssued = false),
            ),
        )
        val service = SessionManagementService(port, ImmediateSessionTransactionRunner())

        val result = service.find(SessionListQuery(GenerationId(1), SessionType.REGULAR))

        result.totalCount shouldBe 1
        result.allCount shouldBe 2
        result.regularCount shouldBe 1
        result.teamCount shouldBe 1
        result.sessions.shouldHaveSize(1)
        result.sessions.single().attendanceSummary.status shouldBe SessionAttendanceStatus.NOT_STARTED
    }

    test("대상 플레이어가 없어도 출석 코드 상태가 있으면 시작 상태로 반환한다") {
        val port = FakeSessionPort(sessions = listOf(record(SessionType.REGULAR, attendanceCodeIssued = true, totalCount = 0)))
        val service = SessionManagementService(port, ImmediateSessionTransactionRunner())

        val result = service.find(SessionListQuery(GenerationId(1)))

        result.sessions.single().attendanceSummary.status shouldBe SessionAttendanceStatus.STARTED
        result.sessions.single().attendanceSummary.totalCount shouldBe 0
    }

    test("코드 없는 REGULAR의 실제 출결 인원과 보고 인원은 미시작 상태에서도 유지한다") {
        val port = FakeSessionPort(sessions = listOf(record(SessionType.REGULAR, false, totalCount = 3,
            hasProcessedAttendance = true, presentCount = 1, undecidedCount = 1, lateCount = 1, reportCount = 2)))
        val summary = SessionManagementService(port, ImmediateSessionTransactionRunner()).find(SessionListQuery(GenerationId(1)))
            .sessions.single().attendanceSummary
        summary shouldBe SessionAttendanceSummary(SessionAttendanceStatus.NOT_STARTED, 3, 1, 0, 1, 1, 2)
    }

    test("TEAM의 시작은 코드가 아닌 실제 판정 여부로 정하고 미정 인원도 숨기지 않는다") {
        listOf(false, true).forEach { processed ->
            val port = FakeSessionPort(sessions = listOf(record(SessionType.TEAM, true, totalCount = 2,
                hasProcessedAttendance = processed, presentCount = if (processed) 1 else 0,
                undecidedCount = if (processed) 1 else 2, reportCount = 1)))
            val summary = SessionManagementService(port, ImmediateSessionTransactionRunner()).find(SessionListQuery(GenerationId(1)))
                .sessions.single().attendanceSummary
            summary.status shouldBe if (processed) SessionAttendanceStatus.STARTED else SessionAttendanceStatus.NOT_STARTED
            summary.totalCount shouldBe 2
            summary.undecidedCount shouldBe if (processed) 1 else 2
            summary.reportCount shouldBe 1
        }
    }

    test("출결이 아직 생성되지 않아도 사전보고 인원은 반환한다") {
        val port = FakeSessionPort(sessions = listOf(record(SessionType.REGULAR, false, totalCount = 0, reportCount = 2)))
        val summary = SessionManagementService(port, ImmediateSessionTransactionRunner()).find(SessionListQuery(GenerationId(1)))
            .sessions.single().attendanceSummary
        summary.status shouldBe SessionAttendanceStatus.NOT_STARTED
        summary.totalCount shouldBe 0
        summary.reportCount shouldBe 2
        summary.lateCount shouldBe 0
    }

    test("종료 시간이 시작 시간보다 빠르면 등록을 거절한다") {
        val service = SessionManagementService(FakeSessionPort(), ImmediateSessionTransactionRunner())

        shouldThrow<IllegalArgumentException> {
            service.create(
                CreateSessionCommand(
                    generationId = GenerationId(1),
                    name = "세션",
                    location = "장소",
                    date = LocalDate.of(2026, 10, 17),
                    startTime = LocalTime.of(18, 0),
                    endTime = LocalTime.of(17, 0),
                    type = SessionType.REGULAR,
                ),
            )
        }
    }

    test("출석이 시작된 세션은 삭제 충돌로 변환한다") {
        val port = FakeSessionPort(deleteResult = DeleteSessionResult.CONFLICT)
        val service = SessionManagementService(port, ImmediateSessionTransactionRunner())

        shouldThrow<SessionDeleteConflictException> {
            service.delete(GenerationId(1), SessionId(1))
        }
    }

    test("같은 기수의 같은 토요일 활성 세션이 있으면 등록을 거절한다") {
        val service = SessionManagementService(
            FakeSessionPort(activeSessionExists = true),
            ImmediateSessionTransactionRunner(),
        )

        shouldThrow<SessionDateConflictException> {
            service.create(
                CreateSessionCommand(
                    generationId = GenerationId(1),
                    name = "중복 세션",
                    location = "장소",
                    date = LocalDate.of(2026, 10, 17),
                    startTime = LocalTime.of(14, 0),
                    endTime = LocalTime.of(18, 0),
                    type = SessionType.REGULAR,
                ),
            )
        }
    }

    test("세션 수정은 공백을 정규화하고 세션 ID와 서울 시각을 유지해 저장한다") {
        val port = FakeSessionPort()
        val service = SessionManagementService(port, ImmediateSessionTransactionRunner())

        service.update(UpdateSessionCommand(GenerationId(1), SessionId(9), "  변경 세션  ", "  새 장소  ",
            LocalDate.of(2026, 10, 17), LocalTime.of(14, 0), LocalTime.of(18, 0), SessionType.REGULAR,
            "  서울특별시 강남구 테헤란로 123  ", BigDecimal("37.50123456"), BigDecimal("127.03924574")))

        port.updatedSession?.id shouldBe SessionId(9)
        port.updatedSession?.name shouldBe "변경 세션"
        port.updatedSession?.location?.name shouldBe "새 장소"
        port.updatedSession?.location?.roadAddress shouldBe "서울특별시 강남구 테헤란로 123"
        port.updatedSession?.location?.latitude shouldBe BigDecimal("37.5012346")
        port.updatedSession?.location?.longitude shouldBe BigDecimal("127.0392457")
        port.updatedSession?.startsAt shouldBe LocalDate.of(2026, 10, 17).atTime(14, 0)
            .atZone(java.time.ZoneId.of("Asia/Seoul")).toInstant()
    }

    test("연결된 기록 때문에 수정이 거부되면 수정 충돌로 변환한다") {
        val port = FakeSessionPort(updateResult = UpdateSessionResult.CONFLICT)
        val service = SessionManagementService(port, ImmediateSessionTransactionRunner())

        shouldThrow<SessionUpdateConflictException> {
            service.update(UpdateSessionCommand(GenerationId(1), SessionId(9), "세션", "장소",
                LocalDate.of(2026, 10, 17), LocalTime.of(14, 0), LocalTime.of(18, 0), SessionType.REGULAR,
                "주소", BigDecimal.ZERO, BigDecimal.ZERO))
        }
    }

    test("REGULAR 생성과 기존 세션 수정에 새 도로명주소와 좌표를 요구한다") {
        val service = SessionManagementService(FakeSessionPort(), ImmediateSessionTransactionRunner())
        val valid = CreateSessionCommand(GenerationId(1), "세션", "장소", LocalDate.of(2026, 10, 17),
            LocalTime.of(14, 0), LocalTime.of(18, 0), SessionType.REGULAR)
        shouldThrow<IllegalArgumentException> { service.create(valid) }
        shouldThrow<IllegalArgumentException> {
            service.update(UpdateSessionCommand(GenerationId(1), SessionId(1), "세션", "장소",
                valid.date, valid.startTime, valid.endTime, SessionType.REGULAR))
        }
        shouldThrow<IllegalArgumentException> {
            service.create(valid.copy(roadAddress = "주소", latitude = BigDecimal.ZERO))
        }
    }

    test("좌표 범위는 반올림 전에 검사하고 유효한 긴 소수는 7자리로 저장한다") {
        val port = FakeSessionPort()
        val service = SessionManagementService(port, ImmediateSessionTransactionRunner())
        val valid = CreateSessionCommand(GenerationId(1), "세션", "장소", LocalDate.of(2026, 10, 17),
            LocalTime.of(14, 0), LocalTime.of(18, 0), SessionType.REGULAR,
            "주소", BigDecimal("37.123456789"), BigDecimal("127.123456789"))
        service.create(valid)
        port.insertedSession?.location?.latitude shouldBe BigDecimal("37.1234568")
        port.insertedSession?.location?.longitude shouldBe BigDecimal("127.1234568")
        shouldThrow<IllegalArgumentException> { service.create(valid.copy(latitude = BigDecimal("90.000000001"))) }
        shouldThrow<IllegalArgumentException> { service.create(valid.copy(longitude = BigDecimal("180.000000001"))) }
    }

    test("TEAM은 모든 장소 속성을 거절한다") {
        val service = SessionManagementService(FakeSessionPort(), ImmediateSessionTransactionRunner())
        val team = CreateSessionCommand(GenerationId(1), "팀 세션", null, LocalDate.of(2026, 10, 18),
            LocalTime.of(14, 0), LocalTime.of(18, 0), SessionType.TEAM)
        service.create(team)
        shouldThrow<IllegalArgumentException> { service.create(team.copy(roadAddress = "주소")) }
        shouldThrow<IllegalArgumentException> { service.create(team.copy(detailAddress = "2층")) }
    }
})

private class ImmediateSessionTransactionRunner : SessionTransactionRunner {
    override fun <T : Any> required(block: () -> T): T = block()
}

private class FakeSessionPort(
    private val sessions: List<SessionRecord> = emptyList(),
    private val deleteResult: DeleteSessionResult = DeleteSessionResult.DELETED,
    private val activeSessionExists: Boolean = false,
    private val updateResult: UpdateSessionResult = UpdateSessionResult.UPDATED,
) : SessionManagementPort {
    var updatedSession: GenerationSession? = null
    var insertedSession: GenerationSession? = null
    override fun generationExists(generationId: GenerationId): Boolean = true

    override fun insert(session: GenerationSession): SessionId {
        insertedSession = session
        return SessionId(1)
    }

    override fun update(session: GenerationSession): UpdateSessionResult {
        updatedSession = session
        return updateResult
    }

    override fun activeSessionExistsOn(generationId: GenerationId, date: LocalDate): Boolean = activeSessionExists

    override fun findActive(generationId: GenerationId): List<SessionRecord> = sessions

    override fun delete(generationId: GenerationId, sessionId: SessionId): DeleteSessionResult = deleteResult
}

private fun record(
    type: SessionType,
    attendanceCodeIssued: Boolean,
    totalCount: Int = 1,
    hasProcessedAttendance: Boolean = false,
    presentCount: Int = 0,
    absentCount: Int = 0,
    undecidedCount: Int = totalCount,
    lateCount: Int = 0,
    reportCount: Int = 0,
): SessionRecord = SessionRecord(
    session = GenerationSession(
        id = SessionId(1),
        generationId = GenerationId(1),
        name = "세션",
        type = type,
        startsAt = LocalDate.of(2026, 10, 17).atTime(14, 0).atZone(java.time.ZoneId.of("Asia/Seoul")).toInstant(),
        endsAt = LocalDate.of(2026, 10, 17).atTime(18, 0).atZone(java.time.ZoneId.of("Asia/Seoul")).toInstant(),
        location = if (type == SessionType.REGULAR) backend.yappplus.session.SessionLocation("장소") else null,
    ),
    attendanceCodeIssued = attendanceCodeIssued,
    hasProcessedAttendance = hasProcessedAttendance,
    totalCount = totalCount,
    presentCount = presentCount,
    absentCount = absentCount,
    undecidedCount = undecidedCount,
    lateCount = lateCount,
    reportCount = reportCount,
)
