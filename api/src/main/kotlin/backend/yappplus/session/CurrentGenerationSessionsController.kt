package backend.yappplus.session

import backend.yappplus.auth.ErrorResponse
import backend.yappplus.session.application.ActiveGenerationConflictException
import backend.yappplus.session.application.CurrentGenerationNotFoundException
import backend.yappplus.session.application.CurrentGenerationSessionItemView
import backend.yappplus.session.application.CurrentGenerationSessionsView
import backend.yappplus.session.application.FindCurrentGenerationSessionsUseCase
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
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import java.math.BigDecimal

data class CurrentGenerationSessionsResponse(
    val generationId: Long,
    val generationNumber: Int,
    val sessions: List<CurrentGenerationSessionItemResponse>,
)

data class CurrentGenerationSessionItemResponse(
    val sessionId: Long,
    val name: String,
    val date: LocalDate,
    @field:Schema(description = "세션 종료 날짜(Asia/Seoul). 당일 일정이면 date와 같다.", requiredMode = Schema.RequiredMode.REQUIRED)
    val endDate: LocalDate,
    val dayOfWeek: DayOfWeek,
    @field:Schema(description = "세션 장소. TEAM이면 null", nullable = true)
    val location: String?,
    val startTime: LocalTime,
    val endTime: LocalTime,
    @field:Schema(allowableValues = ["REGULAR", "TEAM"])
    val type: SessionType,
    @field:Schema(description = "도로명주소. legacy/TEAM이면 null", requiredMode = Schema.RequiredMode.REQUIRED, nullable = true)
    val roadAddress: String?,
    @field:Schema(description = "위도. legacy/TEAM이면 null", requiredMode = Schema.RequiredMode.REQUIRED, nullable = true)
    val latitude: BigDecimal?,
    @field:Schema(description = "경도. legacy/TEAM이면 null", requiredMode = Schema.RequiredMode.REQUIRED, nullable = true)
    val longitude: BigDecimal?,
    @field:Schema(description = "상세주소. 미입력/legacy/TEAM이면 null", requiredMode = Schema.RequiredMode.REQUIRED, nullable = true)
    val detailAddress: String?,
)

@RestController
@RequestMapping("/api/generations/current/sessions")
@Tag(name = "User Sessions", description = "사용자 앱 세션 조회")
@SecurityRequirement(name = "userBearerAuth")
class CurrentGenerationSessionsController(
    private val findCurrentGenerationSessions: FindCurrentGenerationSessionsUseCase,
) {
    @Operation(
        summary = "현재 기수 전체 세션 일정 조회",
        description = "로그인 사용자의 소속 기수와 무관하게 현재 활동 중인 기수의 세션 일정을 모두 조회한다.",
    )
    @ApiResponses(
        value = [
            ApiResponse(
                responseCode = "200",
                description = "조회 성공",
                content = [
                    Content(
                        mediaType = "application/json",
                        schema = Schema(implementation = CurrentGenerationSessionsResponse::class),
                    ),
                ],
            ),
            ApiResponse(
                responseCode = "401",
                description = "AUTHENTICATION_FAILED",
                content = [Content(schema = Schema(implementation = ErrorResponse::class))],
            ),
            ApiResponse(
                responseCode = "404",
                description = "CURRENT_GENERATION_NOT_FOUND",
                content = [Content(schema = Schema(implementation = ErrorResponse::class))],
            ),
            ApiResponse(
                responseCode = "409",
                description = "ACTIVE_GENERATION_CONFLICT",
                content = [Content(schema = Schema(implementation = ErrorResponse::class))],
            ),
        ],
    )
    @GetMapping
    fun find(): CurrentGenerationSessionsResponse = findCurrentGenerationSessions.find().toResponse()

    @ExceptionHandler(CurrentGenerationNotFoundException::class)
    fun currentGenerationNotFound(exception: CurrentGenerationNotFoundException): ResponseEntity<ErrorResponse> =
        ResponseEntity.status(HttpStatus.NOT_FOUND)
            .body(ErrorResponse("CURRENT_GENERATION_NOT_FOUND", exception.message))

    @ExceptionHandler(ActiveGenerationConflictException::class)
    fun activeGenerationConflict(exception: ActiveGenerationConflictException): ResponseEntity<ErrorResponse> =
        ResponseEntity.status(HttpStatus.CONFLICT)
            .body(ErrorResponse("ACTIVE_GENERATION_CONFLICT", exception.message))
}

private fun CurrentGenerationSessionsView.toResponse() = CurrentGenerationSessionsResponse(
    generationId = generationId,
    generationNumber = generationNumber,
    sessions = sessions.map(CurrentGenerationSessionItemView::toResponse),
)

private fun CurrentGenerationSessionItemView.toResponse() = CurrentGenerationSessionItemResponse(
    sessionId = sessionId,
    name = name,
    date = date,
    endDate = endDate,
    dayOfWeek = dayOfWeek,
    location = location,
    roadAddress = roadAddress,
    latitude = latitude,
    longitude = longitude,
    detailAddress = detailAddress,
    startTime = startTime,
    endTime = endTime,
    type = type,
)
