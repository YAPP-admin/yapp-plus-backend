package backend.yappplus.attendance

import backend.yappplus.attendance.application.AttendanceReportAlreadyExistsException
import backend.yappplus.attendance.application.AttendanceReportBlockedByCodeAuthenticationException
import backend.yappplus.attendance.application.AttendanceReportNotEligibleException
import backend.yappplus.attendance.application.AttendanceReportSessionNotFoundException
import backend.yappplus.attendance.application.AttendanceReportSessionConflictException
import backend.yappplus.attendance.application.AttendanceReportSessionChangedException
import backend.yappplus.attendance.application.AttendanceReportWindowClosedException
import backend.yappplus.attendance.application.AttendancePersistenceException
import backend.yappplus.attendance.application.GetCurrentWeekAttendanceReportUseCase
import backend.yappplus.attendance.application.SubmitAttendanceReportCommand
import backend.yappplus.attendance.application.SubmitAttendanceReportUseCase
import backend.yappplus.auth.AUTHENTICATED_USER_ID_ATTRIBUTE
import backend.yappplus.auth.ErrorResponse
import backend.yappplus.user.UserId
import tools.jackson.databind.JsonNode
import io.swagger.v3.oas.annotations.media.ArraySchema
import io.swagger.v3.oas.annotations.media.Content
import io.swagger.v3.oas.annotations.media.Schema
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.responses.ApiResponse
import io.swagger.v3.oas.annotations.responses.ApiResponses
import io.swagger.v3.oas.annotations.security.SecurityRequirement
import io.swagger.v3.oas.annotations.tags.Tag
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestAttribute
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import org.springframework.http.converter.HttpMessageNotReadableException

enum class AttendanceReportRequestType { LATE, EARLY_LEAVE, ABSENT }
data class SubmitAttendanceReportRequest(
    @field:ArraySchema(minItems = 1, maxItems = 2, uniqueItems = true,
        arraySchema = Schema(description = "LATE와 EARLY_LEAVE만 함께 선택할 수 있으며 ABSENT는 단독으로 선택한다."))
    val types: List<AttendanceReportRequestType>,
    @field:Schema(requiredMode = Schema.RequiredMode.REQUIRED, minLength = 2, maxLength = 30,
        description = "필수 공통 사유 원문 문자열. 공백만 불가. 2~30 Unicode 코드포인트이며 trim하지 않는다.")
    val reason: String,
)

data class LegacySubmitAttendanceReportRequest(
    val type: AttendanceReportRequestType,
    @field:Schema(requiredMode = Schema.RequiredMode.REQUIRED, minLength = 2, maxLength = 30)
    val reason: String,
)

data class AttendanceReportResponse(val sessionId: Long, val submittedAt: java.time.Instant, val reportId: Long)

data class CurrentWeekAttendanceReportResponse(
    @field:Schema(requiredMode = Schema.RequiredMode.REQUIRED, nullable = true,
        description = "레거시 클라이언트용 최신 단일 유형. 복수 선택은 types를 사용한다. 미제출이면 null.")
    val type: AttendanceReportRequestType?,
    @field:Schema(requiredMode = Schema.RequiredMode.REQUIRED, nullable = true,
        description = "최신 보고의 사유 원문. 미제출 또는 사유가 없는 과거 보고이면 null.")
    val reason: String?,
    @field:Schema(requiredMode = Schema.RequiredMode.REQUIRED, nullable = true, description = "활성 보고 ID. 미제출이면 null.")
    val reportId: Long?,
    @field:Schema(requiredMode = Schema.RequiredMode.REQUIRED, description = "활성 보고 유형 전체. 미제출이면 빈 배열.")
    val types: List<AttendanceReportRequestType>,
    @field:Schema(requiredMode = Schema.RequiredMode.REQUIRED, nullable = true, description = "최종 보고 시각. 미제출이면 null.")
    val submittedAt: java.time.Instant?,
)

@RestController
@RequestMapping("/api/attendance-reports")
@Tag(name = "User Attendance Reports", description = "사용자 사전 출결 보고")
@SecurityRequirement(name = "userBearerAuth")
internal class AttendanceReportController(
    private val submit: SubmitAttendanceReportUseCase,
    private val query: GetCurrentWeekAttendanceReportUseCase,
) {
    @GetMapping("/current-week")
    @Operation(
        summary = "홈 선택 세션의 본인 사전 출결 보고 조회",
        description = "승인된 현재 기수 PLAYER 본인의 보고를 조회한다. 대상은 같은 시각 홈 GET /api/sessions/current-week 및 보고 POST가 선택하는 세션이다. " +
            "활성 보고 아이디·전체 유형·최종 제출 시각을 반환하며, 구형 필드 type과 reason을 함께 제공한다. " +
            "미제출이면 types는 빈 배열이고 나머지 필드는 null이다. 과거 보고는 reason이 null일 수 있다. " +
            "세션 시작·출석 마감·당일 종료 후에도 홈 대상 보고를 읽을 수 있다. 제출 이력·출결·감점은 변경하지 않는다.",
    )
    @ApiResponses(value = [
        ApiResponse(responseCode = "200", description = "최신 보고 또는 미제출 null 필드 응답"),
        ApiResponse(responseCode = "401", description = "AUTHENTICATION_FAILED"),
        ApiResponse(responseCode = "403", description = "MEMBER_APPROVAL_REQUIRED 또는 ATTENDANCE_REPORT_NOT_ELIGIBLE"),
        ApiResponse(responseCode = "404", description = "ATTENDANCE_SESSION_NOT_FOUND"),
        ApiResponse(responseCode = "409", description = "ATTENDANCE_REPORT_SESSION_CONFLICT"),
        ApiResponse(responseCode = "503", description = "MEMBER_APPROVAL_CHECK_UNAVAILABLE 또는 ATTENDANCE_UNAVAILABLE"),
    ])
    fun currentWeek(@RequestAttribute(AUTHENTICATED_USER_ID_ATTRIBUTE) userId: Long): CurrentWeekAttendanceReportResponse =
        query.getCurrentWeekAttendanceReport(UserId(userId)).let {
            CurrentWeekAttendanceReportResponse(
                it.type?.let { type -> AttendanceReportRequestType.valueOf(type.name) },
                it.reason,
                it.reportId,
                it.types.map { type -> AttendanceReportRequestType.valueOf(type.name) },
                it.submittedAt,
            )
        }

    @PostMapping
    @Operation(
        summary = "홈 선택 세션 사전 출결 보고",
        description = "대상은 GET /api/sessions/current-week가 같은 시각에 보여주는 현재 기수의 세션이다. " +
            "오늘 진행 중·예정·종료 세션을 우선하며 오늘 세션이 없으면 가장 가까운 미래 세션을 선택한다. " +
            "지각·조퇴·결석 보고는 서버 DB 시각이 세션 시작 시각보다 이전이고 출석 미마감일 때만 접수한다. " +
            "시작 정각부터 또는 조기 마감 후에는 409 ATTENDANCE_REPORT_UNAVAILABLE이다. " +
            "홈이 오늘 종료한 세션을 보여주면 그 세션을 대상으로 판정하고 다음 세션으로 건너뛰지 않는다. " +
            "결석 보고 접수 기한과 감점 인정은 별개이며, 일반 결석 감점은 시작 48시간 전까지 제출한 보고만 인정한다. " +
            "types 배열은 지각과 조퇴의 복수 선택을 지원하며 결석은 단독이다. 기존 단건 type과 types를 함께 보낼 수 없다. " +
            "reason은 공통 사유이며 공백만 불가, 2~30 Unicode 코드포인트의 원문을 보존한다. " +
            "같은 세션에 본인의 등록이 이미 있으면 409 ATTENDANCE_REPORT_ALREADY_EXISTS이다.",
    )
    @ApiResponses(
        value = [
            ApiResponse(responseCode = "200", description = "보고 제출 성공"),
            ApiResponse(responseCode = "400", description = "INVALID_ATTENDANCE_REPORT"),
            ApiResponse(responseCode = "403", description = "ATTENDANCE_REPORT_NOT_ELIGIBLE"),
            ApiResponse(responseCode = "404", description = "ATTENDANCE_SESSION_NOT_FOUND"),
            ApiResponse(responseCode = "409", description = "ATTENDANCE_REPORT_UNAVAILABLE, ATTENDANCE_REPORT_SESSION_CONFLICT, ATTENDANCE_REPORT_SESSION_CHANGED 또는 ATTENDANCE_REPORT_ALREADY_EXISTS"),
            ApiResponse(responseCode = "503", description = "ATTENDANCE_UNAVAILABLE"),
        ],
    )
    @io.swagger.v3.oas.annotations.parameters.RequestBody(required = true,
        content = [Content(schema = Schema(oneOf = [SubmitAttendanceReportRequest::class, LegacySubmitAttendanceReportRequest::class]))])
    fun submit(
        @RequestAttribute(AUTHENTICATED_USER_ID_ATTRIBUTE) userId: Long,
        @RequestBody body: JsonNode,
    ): AttendanceReportResponse {
        val selection = parseAttendanceReportSelection(body, allowLegacyType = true)
        return submit.submitAttendanceReport(SubmitAttendanceReportCommand(UserId(userId), selection))
            .let { AttendanceReportResponse(it.sessionId.value, it.submittedAt, it.reportId) }
    }

    @ExceptionHandler(AttendanceReportAlreadyExistsException::class)
    fun alreadyExists(exception: AttendanceReportAlreadyExistsException) = ResponseEntity.status(HttpStatus.CONFLICT)
        .body(ErrorResponse("ATTENDANCE_REPORT_ALREADY_EXISTS", exception.message))

    @ExceptionHandler(AttendanceReportSessionNotFoundException::class)
    fun missing(exception: RuntimeException) = ResponseEntity.status(HttpStatus.NOT_FOUND)
        .body(ErrorResponse("ATTENDANCE_SESSION_NOT_FOUND", exception.message))

    @ExceptionHandler(AttendanceReportNotEligibleException::class)
    fun forbidden(exception: RuntimeException) = ResponseEntity.status(HttpStatus.FORBIDDEN)
        .body(ErrorResponse("ATTENDANCE_REPORT_NOT_ELIGIBLE", exception.message))

    @ExceptionHandler(AttendanceReportBlockedByCodeAuthenticationException::class, AttendanceReportWindowClosedException::class)
    fun conflict(exception: RuntimeException) = ResponseEntity.status(HttpStatus.CONFLICT)
        .body(ErrorResponse("ATTENDANCE_REPORT_UNAVAILABLE", exception.message))

    @ExceptionHandler(AttendanceReportSessionConflictException::class)
    fun sessionConflict(exception: AttendanceReportSessionConflictException) = ResponseEntity.status(HttpStatus.CONFLICT)
        .body(ErrorResponse("ATTENDANCE_REPORT_SESSION_CONFLICT", exception.message))

    @ExceptionHandler(AttendanceReportSessionChangedException::class)
    fun sessionChanged(exception: AttendanceReportSessionChangedException) = ResponseEntity.status(HttpStatus.CONFLICT)
        .body(ErrorResponse("ATTENDANCE_REPORT_SESSION_CHANGED", exception.message))

    @ExceptionHandler(IllegalArgumentException::class, HttpMessageNotReadableException::class)
    fun invalidRequest(exception: Exception) = ResponseEntity.badRequest()
        .body(ErrorResponse("INVALID_ATTENDANCE_REPORT", "출결 보고 요청이 올바르지 않습니다."))

    @ExceptionHandler(AttendancePersistenceException::class)
    fun persistence(exception: AttendancePersistenceException) = ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
        .body(ErrorResponse("ATTENDANCE_UNAVAILABLE", exception.message))
}

internal fun parseAttendanceReportSelection(body: JsonNode, allowLegacyType: Boolean = false): AttendanceReportSelection {
    require(body.isObject) { "Report request must be an object." }
    fun typeOf(value: JsonNode): AttendanceReportType {
        require(value.isString) { "Report type must be a string." }
        return AttendanceReportType.valueOf(value.stringValue())
    }
    val types = if (body.has("types")) {
        require(!body.has("type")) { "Select either types or type." }
        val list = body["types"]
        require(list != null && list.isArray && list.size() in 1..2) { "Report types must be a list of one or two types." }
        (0 until list.size()).map { index -> typeOf(requireNotNull(list[index])) }
    } else {
        require(allowLegacyType) { "Report types are required." }
        listOf(typeOf(requireNotNull(body["type"])))
    }
    val reason = body["reason"]?.takeIf { it.isString }?.stringValue()
        ?: throw IllegalArgumentException("Report reason must be a string.")
    return AttendanceReportSelection.of(types, reason)
}
