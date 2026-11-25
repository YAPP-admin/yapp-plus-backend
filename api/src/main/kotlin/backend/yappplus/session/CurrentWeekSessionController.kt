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
    @field:Schema(description = "이번 주 토요일 세션. dev QA 설정 시 오늘의 지정 세션을 종료 전까지 우선하며, 없으면 null", nullable = true)
    val session: CurrentWeekSessionDetailResponse?,
)

data class CurrentWeekSessionDetailResponse(
    @field:Schema(description = "세션 식별자", example = "42")
    val sessionId: Long,
    @field:Schema(description = "세션 유형: REGULAR은 정규 세션, TEAM은 팀 세션", requiredMode = Schema.RequiredMode.REQUIRED, allowableValues = ["REGULAR", "TEAM"])
    val type: SessionType,
    @field:Schema(description = "세션 이름", example = "유저 플로우 리뷰")
    val name: String,
    @field:Schema(description = "세션 날짜", example = "2026-10-24")
    val date: LocalDate,
    @field:Schema(description = "세션 시작 시간", example = "14:00:00")
    val startTime: LocalTime,
    @field:Schema(description = "세션 종료 시간. 한국 시간 기준이며 startTime과 동일한 형식", example = "18:00:00", requiredMode = Schema.RequiredMode.REQUIRED)
    val endTime: LocalTime,
    @field:Schema(description = "세션 장소. 팀 세션이면 null", example = "DMC 첨단산업센터", nullable = true)
    val location: String?,
    @field:Schema(
        description = "출석 UI 상태. PLAYER 아님(NOT_ELIGIBLE)을 먼저 판정하고, 현재 체크인 기록이 있으면 시간과 관계없이 CHECKED_IN, TEAM의 본인 선택 사진이 심사 중이고 개인 수동 정정이 없으면 PENDING_APPROVAL이며 REGULAR에서는 반환하지 않는다. 그 외 미인증이면 NOT_OPEN 또는 AVAILABLE이다. CHECKED_IN은 인증 완료이며 정상 출석·점수 판정과는 다르다.",
        allowableValues = ["NOT_ELIGIBLE", "NOT_OPEN", "AVAILABLE", "CHECKED_IN", "PENDING_APPROVAL"],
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
    CHECKED_IN,
    PENDING_APPROVAL,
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
        description = "현재 활동 중인 기수의 돌아오는 토요일 세션과 로그인 사용자의 출석 UI 상태를 조회한다. 현재 기수 PLAYER가 아니면 NOT_ELIGIBLE, 본인의 현재 체크인 기록이 있으면 CHECKED_IN을 우선 반환하며 세션 종료 후에도 유지한다. TEAM 최종 제출 사진에 본인이 참석자로 선택되어 PENDING 심사 중이면 PENDING_APPROVAL을 반환하며 종료 후에도 유지한다. REGULAR에는 적용하지 않는다. 개인 STAFF 정정과 CHECKED_IN이 확인 중보다 우선한다. 사진 제출만으로 체크인이 완료되지는 않으며 운영진 승인 등으로 체크인 기록이 생성되어야 한다.",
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
        type = type,
        name = name,
        date = date,
        startTime = startTime,
        endTime = endTime,
        location = location,
        roadAddress = roadAddress,
        latitude = latitude,
        longitude = longitude,
        detailAddress = detailAddress,
        attendanceStatus = CurrentWeekAttendanceStatusResponse.valueOf(attendanceStatus.name),
    )
