package backend.yappplus.session

import backend.yappplus.auth.AUTHENTICATED_USER_ID_ATTRIBUTE
import backend.yappplus.auth.ErrorResponse
import backend.yappplus.session.application.ActiveGenerationConflictException
import backend.yappplus.session.application.CurrentWeekSessionConflictException
import backend.yappplus.session.application.CurrentWeekSessionDetailView
import backend.yappplus.session.application.CurrentWeekSessionView
import backend.yappplus.session.application.CurrentGenerationNotFoundException
import backend.yappplus.session.application.FindCurrentWeekSessionUseCase
import backend.yappplus.user.UserId
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.media.Content
import io.swagger.v3.oas.annotations.media.Schema
import io.swagger.v3.oas.annotations.responses.ApiResponse
import io.swagger.v3.oas.annotations.responses.ApiResponses
import io.swagger.v3.oas.annotations.security.SecurityRequirement
import io.swagger.v3.oas.annotations.tags.Tag
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestAttribute
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import java.time.LocalDate
import java.time.LocalTime
import java.math.BigDecimal

data class CurrentWeekSessionResponse(
    @field:Schema(description = "이번 주 시작일(일요일)", example = "2026-10-18")
    val weekStartDate: LocalDate,
    @field:Schema(description = "이번 주 종료일(토요일)", example = "2026-10-24")
    val weekEndDate: LocalDate,
    @field:Schema(description = "이번 주 토요일 세션. 예정된 세션이 없으면 null", nullable = true)
    val session: CurrentWeekSessionDetailResponse?,
)

data class CurrentWeekSessionDetailResponse(
    @field:Schema(description = "세션 식별자", example = "42")
    val sessionId: Long,
    @field:Schema(description = "세션 이름", example = "유저 플로우 리뷰")
    val name: String,
    @field:Schema(description = "세션 날짜", example = "2026-10-24")
    val date: LocalDate,
    @field:Schema(description = "세션 시작 시간", example = "14:00:00")
    val startTime: LocalTime,
    @field:Schema(description = "세션 장소. 팀 세션이면 null", example = "DMC 첨단산업센터", nullable = true)
    val location: String?,
    @field:Schema(
        description = "출석 UI 상태. 현재 기수 PLAYER 아님, 시간 전/종료 후, 출석 가능",
        allowableValues = ["NOT_ELIGIBLE", "NOT_OPEN", "AVAILABLE"],
    )
    val attendanceStatus: CurrentWeekAttendanceStatusResponse,
    @field:Schema(description = "도로명주소. legacy/TEAM이면 null", requiredMode = Schema.RequiredMode.REQUIRED, nullable = true)
    val roadAddress: String?,
    @field:Schema(description = "위도. legacy/TEAM이면 null", requiredMode = Schema.RequiredMode.REQUIRED, nullable = true)
    val latitude: BigDecimal?,
    @field:Schema(description = "경도. legacy/TEAM이면 null", requiredMode = Schema.RequiredMode.REQUIRED, nullable = true)
    val longitude: BigDecimal?,
    @field:Schema(description = "상세주소. 미입력/legacy/TEAM이면 null", requiredMode = Schema.RequiredMode.REQUIRED, nullable = true)
    val detailAddress: String?,
)

enum class CurrentWeekAttendanceStatusResponse {
    NOT_ELIGIBLE,
    NOT_OPEN,
    AVAILABLE,
}

@RestController
@RequestMapping("/api/sessions")
@Tag(name = "User Sessions", description = "사용자 앱 세션 조회")
@SecurityRequirement(name = "userBearerAuth")
class CurrentWeekSessionController(
    private val findCurrentWeekSession: FindCurrentWeekSessionUseCase,
) {
    @Operation(
        summary = "이번 주 세션 조회",
        description = "현재 활동 중인 기수의 돌아오는 토요일 세션과 로그인 사용자의 출석 UI 상태를 조회한다.",
    )
    @ApiResponses(
        value = [
            ApiResponse(
                responseCode = "200",
                description = "조회 성공. 토요일 세션이 없으면 session은 null",
                content = [Content(schema = Schema(implementation = CurrentWeekSessionResponse::class))],
            ),
            ApiResponse(
                responseCode = "404",
                description = "CURRENT_GENERATION_NOT_FOUND",
                content = [Content(schema = Schema(implementation = ErrorResponse::class))],
            ),
            ApiResponse(
                responseCode = "401",
                description = "AUTHENTICATION_FAILED",
                content = [Content(schema = Schema(implementation = ErrorResponse::class))],
            ),
            ApiResponse(
                responseCode = "409",
                description = "ACTIVE_GENERATION_CONFLICT 또는 CURRENT_WEEK_SESSION_CONFLICT",
                content = [Content(schema = Schema(implementation = ErrorResponse::class))],
            ),
        ],
    )
    @GetMapping("/current-week")
    fun find(
        @RequestAttribute(AUTHENTICATED_USER_ID_ATTRIBUTE) userId: Long,
    ): CurrentWeekSessionResponse = findCurrentWeekSession.find(UserId(userId)).toResponse()

    @ExceptionHandler(ActiveGenerationConflictException::class)
    fun activeGenerationConflict(exception: ActiveGenerationConflictException): ResponseEntity<ErrorResponse> =
        ResponseEntity.status(HttpStatus.CONFLICT)
            .body(ErrorResponse("ACTIVE_GENERATION_CONFLICT", exception.message))

    @ExceptionHandler(CurrentWeekSessionConflictException::class)
    fun currentWeekSessionConflict(exception: CurrentWeekSessionConflictException): ResponseEntity<ErrorResponse> =
        ResponseEntity.status(HttpStatus.CONFLICT)
            .body(ErrorResponse("CURRENT_WEEK_SESSION_CONFLICT", exception.message))

    @ExceptionHandler(CurrentGenerationNotFoundException::class)
    fun currentGenerationNotFound(exception: CurrentGenerationNotFoundException): ResponseEntity<ErrorResponse> =
        ResponseEntity.status(HttpStatus.NOT_FOUND)
            .body(ErrorResponse("CURRENT_GENERATION_NOT_FOUND", exception.message))
}

private fun CurrentWeekSessionView.toResponse(): CurrentWeekSessionResponse = CurrentWeekSessionResponse(
    weekStartDate = weekStartDate,
    weekEndDate = weekEndDate,
    session = session?.toResponse(),
)

private fun CurrentWeekSessionDetailView.toResponse(): CurrentWeekSessionDetailResponse =
    CurrentWeekSessionDetailResponse(
        sessionId = sessionId,
        name = name,
        date = date,
        startTime = startTime,
        location = location,
        roadAddress = roadAddress,
        latitude = latitude,
        longitude = longitude,
        detailAddress = detailAddress,
        attendanceStatus = CurrentWeekAttendanceStatusResponse.valueOf(attendanceStatus.name),
    )
