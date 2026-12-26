package backend.yappplus.session

import backend.yappplus.attendance.AttendanceDisplayStatus
import backend.yappplus.auth.AUTHENTICATED_USER_ID_ATTRIBUTE
import backend.yappplus.auth.ErrorResponse
import backend.yappplus.session.application.ActiveGenerationConflictException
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
    @field:Schema(description = "현재 KST 달력 주의 일요일. 선택 세션이 이 주에 속한다는 의미는 아니다.")
    val weekStartDate: LocalDate,
    @field:Schema(description = "현재 KST 달력 주의 토요일. 선택 세션은 다음 주 이후일 수 있다.")
    val weekEndDate: LocalDate,
    @field:Schema(description = "요일과 무관한 홈 선택 세션. 오늘 진행 중·예정·종료 순으로 선택하고 오늘 세션이 없으면 가장 가까운 미래 세션을 반환한다. 대상이 없으면 null", nullable = true)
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
    val endDate: LocalDate,
    @field:Schema(description = "세션 시작 시간", example = "14:00:00")
    val startTime: LocalTime,
    @field:Schema(description = "세션 종료 시간. 한국 시간 기준이며 startTime과 동일한 형식", example = "18:00:00", requiredMode = Schema.RequiredMode.REQUIRED)
    val endTime: LocalTime,
    @field:Schema(description = "세션 장소. 팀 세션이면 null", example = "DMC 첨단산업센터", nullable = true)
    val location: String?,
    @field:Schema(
        description = "출석 UI 상태. PLAYER 아님(NOT_ELIGIBLE)을 먼저 판정하고, 현재 체크인 기록이 있으면 시간과 관계없이 CHECKED_IN, TEAM 사진 제출 당시 팀원은 검토 중 PENDING_APPROVAL, 승인 사진 미선택 시 ABSENT, 반려 사진 선택 시 REJECTED이다. 그 외 미인증이면 NOT_OPEN 또는 AVAILABLE이다. CHECKED_IN은 인증 완료이며 정상 출석·점수 판정과는 다르다.",
        allowableValues = ["NOT_ELIGIBLE", "NOT_OPEN", "AVAILABLE", "CHECKED_IN", "PENDING_APPROVAL", "ABSENT", "REJECTED"],
    )
    val attendanceStatus: CurrentWeekAttendanceStatusResponse,
    @field:Schema(
        description = "본인 출석 이력과 같은 기준으로 계산한 최신 출결 판정. 현재 기수 PLAYER가 아니면 null, 판정 전이면 UNDECIDED, 레거시 공결은 EXCUSED_ABSENCE.",
        requiredMode = Schema.RequiredMode.REQUIRED,
        nullable = true,
    )
    val attendanceDisplayStatus: AttendanceDisplayStatus?,
    @field:Schema(description = "지금 팀 사진 제출 또는 재제출 가능 여부. REGULAR에서는 false", requiredMode = Schema.RequiredMode.REQUIRED)
    val canSubmitTeamPhoto: Boolean,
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
    @Schema(description = "인증 시간창 밖이거나 운영진 결석·공결 확정으로 추가 인증이 불가능함")
    NOT_OPEN,
    AVAILABLE,
    CHECKED_IN,
    PENDING_APPROVAL,
    ABSENT,
    REJECTED,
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
        description = "현재 활동 기수의 비삭제 REGULAR·TEAM을 요일과 무관하게 조회한다. 진행 중(startsAt<=now<endsAt)은 시작시각·ID 역순, 오늘 예정은 시작시각·ID 오름차순, 종료는 종료시각·시작시각·ID 역순으로 우선 선택한다. 오늘 세션이 없으면 가장 가까운 미래 세션을 시작시각·ID 오름차순으로 선택하며 주차 제한은 없다. 오늘은 KST 자정 이상 다음 날 자정 미만이다. 전날 시작한 세션도 아직 진행 중이면 우선 후보에 포함하며 endDate는 KST 종료 날짜다. weekStartDate/weekEndDate는 현재 KST 일요일~토요일이며 선택 세션은 이 범위 밖일 수 있다. 현재 기수 PLAYER가 아니면 NOT_ELIGIBLE이다. 운영진이 출석·지각·조퇴로 확정하면 실제 시각 없이도 CHECKED_IN이며, 결석·공결로 확정하면 보존된 실제 시각과 무관하게 NOT_OPEN으로 추가 인증을 막는다. 그 외에는 본인의 현재 체크인 기록이 있으면 CHECKED_IN을 우선 반환하며 세션 종료 후에도 유지한다. TEAM 최신 사진이 심사 중이면 제출 당시 선택·미선택 팀원 모두 PENDING_APPROVAL이다. 승인 사진 미선택은 ABSENT, 반려 사진 선택은 REJECTED이며 종료 후에도 유지한다. 제출 가능 여부는 canSubmitTeamPhoto를 확인한다. REGULAR에는 적용하지 않는다. 개인 STAFF 정정과 CHECKED_IN이 확인 중보다 우선한다. 미인증·미마감 상태에서 REGULAR는 시작 20분 전부터, TEAM은 시작 정각부터 종료 직전까지 AVAILABLE이다. 그 외 미인증 상태는 NOT_OPEN이다. 사진 제출만으로 체크인이 완료되지는 않으며 운영진 승인 등으로 체크인 기록이 생성되어야 한다.",
    )
    @ApiResponses(
        value = [
            ApiResponse(
                responseCode = "200",
                description = "조회 성공. 오늘 세션과 미래 세션이 모두 없으면 session은 null",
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
                description = "ACTIVE_GENERATION_CONFLICT",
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
        endDate = endDate,
        startTime = startTime,
        endTime = endTime,
        location = location,
        roadAddress = roadAddress,
        latitude = latitude,
        longitude = longitude,
        detailAddress = detailAddress,
        attendanceStatus = CurrentWeekAttendanceStatusResponse.valueOf(attendanceStatus.name),
        attendanceDisplayStatus = attendanceDisplayStatus,
        canSubmitTeamPhoto = canSubmitTeamPhoto,
    )
