package backend.yappplus.session

import backend.yappplus.auth.ErrorResponse
import backend.yappplus.session.application.CreateSessionCommand
import backend.yappplus.session.application.CreateSessionUseCase
import backend.yappplus.session.application.UpdateSessionCommand
import backend.yappplus.session.application.UpdateSessionUseCase
import backend.yappplus.session.application.SessionUpdateConflictException
import backend.yappplus.session.application.GenerationNotFoundException
import backend.yappplus.session.application.DeleteSessionUseCase
import backend.yappplus.session.application.FindSessionsUseCase
import backend.yappplus.session.application.SessionListQuery
import backend.yappplus.session.application.SessionListView
import backend.yappplus.session.application.SessionNotFoundException
import backend.yappplus.session.application.SessionDeleteConflictException
import backend.yappplus.session.application.SessionDateConflictException
import backend.yappplus.session.SessionType
import backend.yappplus.user.GenerationId
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.Parameter
import io.swagger.v3.oas.annotations.enums.ParameterIn
import io.swagger.v3.oas.annotations.media.Schema
import io.swagger.v3.oas.annotations.responses.ApiResponse
import io.swagger.v3.oas.annotations.responses.ApiResponses
import io.swagger.v3.oas.annotations.security.SecurityRequirement
import io.swagger.v3.oas.annotations.tags.Tag
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.HttpMediaTypeNotSupportedException
import org.springframework.http.converter.HttpMessageNotReadableException
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.math.BigDecimal

data class CreateSessionRequest(
    @field:Schema(requiredMode = Schema.RequiredMode.REQUIRED, example = "정기 세션")
    val name: String,
    @field:Schema(description = "REGULAR 세션 장소. TEAM이면 null", example = "강남 모임 공간", nullable = true)
    val location: String?,
    @field:Schema(description = "기존 단일 날짜 요청용. startDate/endDate와 함께 보낼 수 없다.", deprecated = true)
    val date: LocalDate? = null,
    @field:Schema(requiredMode = Schema.RequiredMode.REQUIRED, example = "14:00")
    val startTime: LocalTime,
    @field:Schema(requiredMode = Schema.RequiredMode.REQUIRED, example = "18:00")
    val endTime: LocalTime,
    @field:Schema(requiredMode = Schema.RequiredMode.REQUIRED, allowableValues = ["REGULAR", "TEAM"])
    val type: SessionType,
    @field:Schema(description = "REGULAR 필수 도로명주소, TEAM은 null. 최대 255자", nullable = true)
    val roadAddress: String? = null,
    @field:Schema(description = "REGULAR 필수 위도(-90~90). 저장 시 소수점 7자리 HALF_UP 반올림, TEAM은 null", nullable = true)
    val latitude: BigDecimal? = null,
    @field:Schema(description = "REGULAR 필수 경도(-180~180). 저장 시 소수점 7자리 HALF_UP 반올림, TEAM은 null", nullable = true)
    val longitude: BigDecimal? = null,
    @field:Schema(description = "REGULAR 선택 상세주소, TEAM은 null. 최대 255자", nullable = true)
    val detailAddress: String? = null,
    @field:Schema(description = "KST 시작 날짜. endDate와 함께 전달한다.", example = "2026-10-17")
    val startDate: LocalDate? = null,
    @field:Schema(description = "KST 종료 날짜. startDate와 함께 전달한다.", example = "2026-10-18")
    val endDate: LocalDate? = null,
) {
    fun dates(): Pair<LocalDate, LocalDate> = when {
        date != null && startDate == null && endDate == null -> date to date
        date == null && startDate != null && endDate != null -> startDate to endDate
        else -> throw IllegalArgumentException("Provide startDate and endDate together, or date alone.")
    }
}

data class CreateSessionResponse(val sessionId: Long)

data class SessionListResponse(
    val totalCount: Int,
    val allCount: Int,
    val regularCount: Int,
    val teamCount: Int,
    val sessions: List<AdminSessionResponse>,
)

enum class AdminSessionAttendancePhase { OPEN, CLOSED }

data class AdminSessionResponse(
    val sessionId: Long,
    val name: String,
    val location: String?,
    val date: LocalDate,
    val startDate: LocalDate,
    val endDate: LocalDate,
    val startTime: LocalTime,
    val endTime: LocalTime,
    val type: SessionType,
    val attendanceSummary: AttendanceSummaryResponse,
    @field:Schema(description = "도로명주소. legacy/TEAM이면 null", requiredMode = Schema.RequiredMode.REQUIRED, nullable = true)
    val roadAddress: String?,
    @field:Schema(description = "위도. legacy/TEAM이면 null", requiredMode = Schema.RequiredMode.REQUIRED, nullable = true)
    val latitude: BigDecimal?,
    @field:Schema(description = "경도. legacy/TEAM이면 null", requiredMode = Schema.RequiredMode.REQUIRED, nullable = true)
    val longitude: BigDecimal?,
    @field:Schema(description = "상세주소. 미입력/legacy/TEAM이면 null", requiredMode = Schema.RequiredMode.REQUIRED, nullable = true)
    val detailAddress: String?,
    @field:Schema(description = "저장된 마감 시각이 없으면 OPEN(미마감), 있으면 CLOSED. OPEN은 출석 인증 가능 시간이나 세션 진행 중을 뜻하지 않는다.", requiredMode = Schema.RequiredMode.REQUIRED)
    val attendancePhase: AdminSessionAttendancePhase,
    @field:Schema(description = "DB에 저장된 실제 출석 마감 시각(UTC). 미마감/종료 전 취소 성공 시 null, 반복 마감은 최초 시각 유지, 취소 후 재마감은 새 시각.", requiredMode = Schema.RequiredMode.REQUIRED, nullable = true)
    val attendanceClosedAt: Instant?,
)

data class AttendanceSummaryResponse(
    @field:Schema(description = "REGULAR은 출석 코드 발급, TEAM은 미정이 아닌 출결 판정이 있으면 STARTED. 인원 집계와 독립적이다.")
    val status: AttendanceSummaryStatus,
    @field:Schema(description = "저장된 전체 출결 기록 수. NOT_STARTED여도 실제 값을 반환한다.", minimum = "0")
    val totalCount: Int,
    @field:Schema(description = "현재 저장 상태가 PRESENT인 인원", minimum = "0")
    val presentCount: Int,
    @field:Schema(description = "현재 저장 상태가 ABSENT인 인원", minimum = "0")
    val absentCount: Int,
    @field:Schema(description = "현재 저장 상태가 UNDECIDED인 인원", minimum = "0")
    val undecidedCount: Int,
    @field:Schema(description = "현재 저장 상태가 LATE_ONE_HOUR 또는 LATE_THREE_HOUR인 인원 합계", requiredMode = Schema.RequiredMode.REQUIRED, minimum = "0")
    val lateCount: Int,
    @field:Schema(description = "해당 기수·세션의 보고 제출 인원. 반복·여러 종류는 1명, 감점 기한과 무관하며 출석 시작 전에도 집계한다.", requiredMode = Schema.RequiredMode.REQUIRED, minimum = "0")
    val reportCount: Int,
)

enum class AttendanceSummaryStatus {
    NOT_STARTED,
    STARTED,
}

@RestController
@RequestMapping("/api/admin/generations/{generationId}/sessions")
@Tag(name = "Admin Sessions", description = "기수별 세션 등록·조회·수정·삭제")
@SecurityRequirement(name = "staffBearerAuth")
class SessionController(
    private val createSession: CreateSessionUseCase,
    private val updateSession: UpdateSessionUseCase,
    private val findSessions: FindSessionsUseCase,
    private val deleteSession: DeleteSessionUseCase,
) {
    @Operation(summary = "기수 세션 등록", description = "KST startDate와 endDate를 함께 받는다. 기존 date만 보내면 같은 날짜로 처리한다. 종료 일시는 시작 일시보다 늦어야 한다.")
    @ApiResponses(
        value = [
            ApiResponse(responseCode = "201", description = "등록 성공"),
            ApiResponse(responseCode = "400", description = "세션 입력값 오류"),
            ApiResponse(responseCode = "401", description = "인증 실패"),
            ApiResponse(responseCode = "404", description = "기수 없음"),
            ApiResponse(responseCode = "409", description = "SESSION_DATE_CONFLICT"),
        ],
    )
    @PostMapping
    fun create(
        @PathVariable generationId: Long,
        @RequestBody request: CreateSessionRequest,
    ): ResponseEntity<CreateSessionResponse> {
        val (startDate, endDate) = request.dates()
        val sessionId = createSession.create(
            CreateSessionCommand(
                generationId = GenerationId(generationId),
                name = request.name,
                location = request.location,
                date = startDate,
                endDate = endDate,
                startTime = request.startTime,
                endTime = request.endTime,
                type = request.type,
                roadAddress = request.roadAddress,
                latitude = request.latitude,
                longitude = request.longitude,
                detailAddress = request.detailAddress,
            ),
        )
        return ResponseEntity.status(HttpStatus.CREATED).body(CreateSessionResponse(sessionId.value))
    }

    @Operation(summary = "기수 세션 수정", description = "생성과 동일한 본문으로 세션 정보를 전체 덮어쓴다. 현행 사전보고가 있으면 시각·유형 변경을 제한하며 이름·장소 변경은 허용한다. 연결된 다른 출결 자료의 보호 정책도 유지한다.")
    @ApiResponses(
        value = [
            ApiResponse(responseCode = "204", description = "수정 성공"),
            ApiResponse(responseCode = "400", description = "INVALID_SESSION_REQUEST"),
            ApiResponse(responseCode = "401", description = "STAFF_AUTHENTICATION_FAILED"),
            ApiResponse(responseCode = "404", description = "SESSION_NOT_FOUND"),
            ApiResponse(responseCode = "409", description = "SESSION_UPDATE_CONFLICT 또는 SESSION_DATE_CONFLICT"),
        ],
    )
    @PutMapping("/{sessionId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun update(
        @PathVariable generationId: Long,
        @PathVariable sessionId: Long,
        @RequestBody request: CreateSessionRequest,
    ) {
        val (startDate, endDate) = request.dates()
        updateSession.update(
            UpdateSessionCommand(
                generationId = GenerationId(generationId),
                sessionId = SessionId(sessionId),
                name = request.name,
                location = request.location,
                date = startDate,
                endDate = endDate,
                startTime = request.startTime,
                endTime = request.endTime,
                type = request.type,
                roadAddress = request.roadAddress,
                latitude = request.latitude,
                longitude = request.longitude,
                detailAddress = request.detailAddress,
            ),
        )
    }

    @Operation(summary = "기수 세션 목록 조회", description = "기수의 세션을 유형별로 페이지네이션 없이 조회한다.")
    @ApiResponses(
        value = [
            ApiResponse(responseCode = "200", description = "조회 성공"),
            ApiResponse(responseCode = "401", description = "인증 실패"),
            ApiResponse(responseCode = "404", description = "기수 없음"),
        ],
    )
    @GetMapping
    fun find(
        @PathVariable generationId: Long,
        @Parameter(
            description = "세션 유형. 생략하면 ALL",
            `in` = ParameterIn.QUERY,
        )
        @RequestParam(defaultValue = "ALL") type: SessionTypeFilter,
    ): SessionListResponse = findSessions.find(
        SessionListQuery(GenerationId(generationId), type.toSessionType()),
    ).toResponse()

    @Operation(summary = "기수 세션 삭제", description = "출석 코드·출석 레코드·현행 사전보고가 없는 세션 한 건을 soft delete한다. 현행 사전보고만 있어도 SESSION_DELETE_CONFLICT다.")
    @ApiResponses(
        value = [
            ApiResponse(responseCode = "204", description = "삭제 성공"),
            ApiResponse(responseCode = "401", description = "인증 실패"),
            ApiResponse(responseCode = "404", description = "세션 없음"),
            ApiResponse(responseCode = "409", description = "출결 또는 보고가 연결된 세션"),
        ],
    )
    @DeleteMapping("/{sessionId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun delete(
        @PathVariable generationId: Long,
        @PathVariable sessionId: Long,
    ) {
        deleteSession.delete(GenerationId(generationId), backend.yappplus.session.SessionId(sessionId))
    }

    @ExceptionHandler(GenerationNotFoundException::class)
    fun generationNotFound(exception: GenerationNotFoundException): ResponseEntity<ErrorResponse> =
        ResponseEntity.status(HttpStatus.NOT_FOUND).body(ErrorResponse("GENERATION_NOT_FOUND", exception.message))

    @ExceptionHandler(SessionNotFoundException::class)
    fun sessionNotFound(exception: SessionNotFoundException): ResponseEntity<ErrorResponse> =
        ResponseEntity.status(HttpStatus.NOT_FOUND).body(ErrorResponse("SESSION_NOT_FOUND", exception.message))

    @ExceptionHandler(SessionDeleteConflictException::class)
    fun deleteConflict(exception: SessionDeleteConflictException): ResponseEntity<ErrorResponse> =
        ResponseEntity.status(HttpStatus.CONFLICT).body(ErrorResponse("SESSION_DELETE_CONFLICT", exception.message))

    @ExceptionHandler(SessionUpdateConflictException::class)
    fun updateConflict(exception: SessionUpdateConflictException): ResponseEntity<ErrorResponse> =
        ResponseEntity.status(HttpStatus.CONFLICT).body(ErrorResponse("SESSION_UPDATE_CONFLICT", exception.message))

    @ExceptionHandler(SessionDateConflictException::class)
    fun dateConflict(exception: SessionDateConflictException): ResponseEntity<ErrorResponse> =
        ResponseEntity.status(HttpStatus.CONFLICT).body(ErrorResponse("SESSION_DATE_CONFLICT", exception.message))

    @ExceptionHandler(
        IllegalArgumentException::class,
        HttpMessageNotReadableException::class,
        MethodArgumentTypeMismatchException::class,
        HttpMediaTypeNotSupportedException::class,
    )
    fun invalid(exception: Exception): ResponseEntity<ErrorResponse> =
        ResponseEntity.badRequest().body(ErrorResponse("INVALID_SESSION_REQUEST", exception.message))
}

enum class SessionTypeFilter {
    ALL,
    REGULAR,
    TEAM,
    ;

    fun toSessionType(): SessionType? = when (this) {
        ALL -> null
        REGULAR -> SessionType.REGULAR
        TEAM -> SessionType.TEAM
    }
}

private fun SessionListView.toResponse(): SessionListResponse = SessionListResponse(
    totalCount = totalCount,
    allCount = allCount,
    regularCount = regularCount,
    teamCount = teamCount,
    sessions = sessions.map {
        AdminSessionResponse(
            sessionId = it.sessionId.value,
            name = it.name,
            location = it.location,
            roadAddress = it.roadAddress,
            latitude = it.latitude,
            longitude = it.longitude,
            detailAddress = it.detailAddress,
            date = it.date,
            startDate = it.date,
            endDate = it.endDate,
            startTime = it.startTime,
            endTime = it.endTime,
            type = it.type,
            attendancePhase = if (it.attendanceClosedAt == null) AdminSessionAttendancePhase.OPEN else AdminSessionAttendancePhase.CLOSED,
            attendanceClosedAt = it.attendanceClosedAt,
            attendanceSummary = AttendanceSummaryResponse(
                status = AttendanceSummaryStatus.valueOf(it.attendanceSummary.status.name),
                totalCount = it.attendanceSummary.totalCount,
                presentCount = it.attendanceSummary.presentCount,
                absentCount = it.attendanceSummary.absentCount,
                undecidedCount = it.attendanceSummary.undecidedCount,
                lateCount = it.attendanceSummary.lateCount,
                reportCount = it.attendanceSummary.reportCount,
            ),
        )
    },
)
