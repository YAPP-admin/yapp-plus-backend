package backend.yappplus.session

import backend.yappplus.session.application.CreateSessionCommand
import backend.yappplus.session.application.CreateSessionUseCase
import backend.yappplus.session.application.UpdateSessionCommand
import backend.yappplus.session.application.UpdateSessionUseCase
import backend.yappplus.session.application.DeleteSessionUseCase
import backend.yappplus.session.application.FindSessionsUseCase
import backend.yappplus.session.application.SessionAttendanceStatus
import backend.yappplus.session.application.SessionAttendanceSummary
import backend.yappplus.session.application.SessionDateConflictException
import backend.yappplus.session.application.SessionUpdateConflictException
import backend.yappplus.session.application.SessionListQuery
import backend.yappplus.session.application.SessionListView
import backend.yappplus.user.GenerationId
import io.kotest.core.extensions.ApplyExtension
import io.kotest.core.spec.style.FunSpec
import io.kotest.extensions.spring.SpringExtension
import io.kotest.matchers.shouldBe
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import java.time.LocalDate
import java.time.LocalTime
import java.math.BigDecimal

@WebMvcTest(
    controllers = [SessionController::class],
)
@Import(SessionControllerTestConfiguration::class)
@ApplyExtension(SpringExtension::class)
internal class SessionControllerTest @Autowired constructor(
    private val mockMvc: MockMvc,
    @Qualifier("createSession")
    private val createSessionUseCase: CreateSessionUseCase,
    @Qualifier("updateSession")
    private val updateSessionUseCase: UpdateSessionUseCase,
) : FunSpec({
    beforeTest {
        (createSessionUseCase as SessionUseCaseStub).createFailure = null
        (updateSessionUseCase as SessionUseCaseStub).updateFailure = null
    }
    test("세션 등록 요청을 생성 유스케이스로 전달하고 201을 반환한다") {
        mockMvc.perform(
            post("/api/admin/generations/33/sessions")
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    """{"name":"정기 세션","location":"강남 모임 공간","roadAddress":"도로명주소","latitude":37.123456789,"longitude":127.123456789,"detailAddress":"2층","date":"2026-10-17","startTime":"14:00","endTime":"18:00","type":"REGULAR"}""",
                ),
        )
            .andExpect(status().isCreated)
            .andExpect(jsonPath("$.sessionId").value(42))
        (createSessionUseCase as SessionUseCaseStub).lastCreate?.roadAddress shouldBe "도로명주소"
        (createSessionUseCase as SessionUseCaseStub).lastCreate?.latitude shouldBe BigDecimal("37.123456789")
    }

    test("TEAM 세션은 location 없이 등록 요청할 수 있다") {
        mockMvc.perform(
            post("/api/admin/generations/33/sessions")
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    """{"name":"팀 세션","date":"2026-10-18","startTime":"14:00","endTime":"18:00","type":"TEAM"}""",
                ),
        ).andExpect(status().isCreated)
    }

    test("세션 목록은 필터 count와 출결 요약을 반환한다") {
        mockMvc.perform(
            get("/api/admin/generations/33/sessions")
                .queryParam("type", "REGULAR"),
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.totalCount").value(1))
            .andExpect(jsonPath("$.allCount").value(1))
            .andExpect(jsonPath("$.sessions[0].attendanceSummary.status").value("NOT_STARTED"))
            .andExpect(jsonPath("$.sessions[0].attendanceSummary.lateCount").value(1))
            .andExpect(jsonPath("$.sessions[0].attendanceSummary.reportCount").value(2))
            .andExpect(jsonPath("$.sessions[0].roadAddress").value("도로명주소"))
            .andExpect(jsonPath("$.sessions[0].latitude").value(37.1234568))
    }

    test("세션 삭제는 204를 반환한다") {
        mockMvc.perform(delete("/api/admin/generations/33/sessions/42"))
            .andExpect(status().isNoContent)
    }

    test("세션 수정은 전체 본문을 전달하고 204를 반환한다") {
        mockMvc.perform(
            put("/api/admin/generations/33/sessions/42")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"name":"변경 세션","location":"새 장소","roadAddress":"새 도로명주소","latitude":37.5,"longitude":127.0,"date":"2026-10-17","startTime":"14:00","endTime":"18:00","type":"REGULAR"}"""),
        ).andExpect(status().isNoContent)
        (updateSessionUseCase as SessionUseCaseStub).lastUpdate?.sessionId shouldBe SessionId(42)
        (updateSessionUseCase as SessionUseCaseStub).lastUpdate?.name shouldBe "변경 세션"
        (updateSessionUseCase as SessionUseCaseStub).lastUpdate?.roadAddress shouldBe "새 도로명주소"
    }

    test("출결 자료와 충돌하는 세션 수정은 409와 수정 충돌 코드를 반환한다") {
        (updateSessionUseCase as SessionUseCaseStub).updateFailure = SessionUpdateConflictException(SessionId(42))
        mockMvc.perform(
            put("/api/admin/generations/33/sessions/42")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"name":"변경 세션","location":"새 장소","date":"2026-10-17","startTime":"14:00","endTime":"18:00","type":"REGULAR"}"""),
        ).andExpect(status().isConflict).andExpect(jsonPath("$.code").value("SESSION_UPDATE_CONFLICT"))
    }

    test("지원하지 않는 세션 유형은 400과 오류 코드를 반환한다") {
        mockMvc.perform(get("/api/admin/generations/33/sessions").queryParam("type", "UNKNOWN"))
            .andExpect(status().isBadRequest)
            .andExpect(jsonPath("$.code").value("INVALID_SESSION_REQUEST"))
    }

    test("같은 토요일 세션이 이미 있으면 409와 날짜 충돌 코드를 반환한다") {
        (createSessionUseCase as SessionUseCaseStub).createFailure =
            SessionDateConflictException(GenerationId(33), LocalDate.of(2026, 10, 17))

        mockMvc.perform(
            post("/api/admin/generations/33/sessions")
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    """{"name":"중복 세션","location":"강남","date":"2026-10-17","startTime":"15:00","endTime":"18:00","type":"REGULAR"}""",
                ),
        )
            .andExpect(status().isConflict)
            .andExpect(jsonPath("$.code").value("SESSION_DATE_CONFLICT"))
    }
})

@TestConfiguration(proxyBeanMethods = false)
internal class SessionControllerTestConfiguration {
    @Bean
    fun createSession(): CreateSessionUseCase = SessionUseCaseStub()

    @Bean
    fun updateSession(): UpdateSessionUseCase = SessionUseCaseStub()

    @Bean
    fun findSessions(): FindSessionsUseCase = SessionUseCaseStub()

    @Bean
    fun deleteSession(): DeleteSessionUseCase = SessionUseCaseStub()
}

internal class SessionUseCaseStub : CreateSessionUseCase, UpdateSessionUseCase, FindSessionsUseCase, DeleteSessionUseCase {
    var createFailure: RuntimeException? = null
    var updateFailure: RuntimeException? = null
    var lastUpdate: UpdateSessionCommand? = null
    var lastCreate: CreateSessionCommand? = null

    override fun create(command: CreateSessionCommand): SessionId {
        lastCreate = command
        createFailure?.let { throw it }
        return SessionId(42)
    }

    override fun update(command: UpdateSessionCommand) {
        lastUpdate = command
        updateFailure?.let { throw it }
    }

    override fun find(query: SessionListQuery): SessionListView = SessionListView(
        totalCount = 1,
        allCount = 1,
        regularCount = 1,
        teamCount = 0,
        sessions = listOf(
            backend.yappplus.session.application.SessionView(
                sessionId = SessionId(42),
                name = "정기 세션",
                location = "강남 모임 공간",
                date = LocalDate.of(2026, 10, 17),
                startTime = LocalTime.of(14, 0),
                endTime = LocalTime.of(18, 0),
                type = SessionType.REGULAR,
                attendanceSummary = SessionAttendanceSummary(
                    status = SessionAttendanceStatus.NOT_STARTED,
                    totalCount = 1,
                    presentCount = 0,
                    absentCount = 0,
                    undecidedCount = 0,
                    lateCount = 1,
                    reportCount = 2,
                ),
                roadAddress = "도로명주소",
                latitude = BigDecimal("37.1234568"),
                longitude = BigDecimal("127.1234568"),
                detailAddress = "2층",
            ),
        ),
    )

    override fun delete(generationId: GenerationId, sessionId: SessionId) = Unit
}
