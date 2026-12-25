package backend.yappplus.gathering

import backend.yappplus.auth.ApiErrorCode
import backend.yappplus.auth.ErrorResponse
import backend.yappplus.gathering.application.AdminGatheringCertification
import backend.yappplus.gathering.application.AdminGatheringCertificationPort
import backend.yappplus.gathering.application.AdminGatheringCertificationQuery
import backend.yappplus.gathering.application.GatheringCertificationStatus
import backend.yappplus.gathering.application.GatheringNotActiveException
import backend.yappplus.gathering.application.GatheringNotFoundException
import backend.yappplus.gathering.application.GatheringPersistenceException
import com.fasterxml.jackson.annotation.JsonInclude
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.Parameter
import io.swagger.v3.oas.annotations.media.Content
import io.swagger.v3.oas.annotations.media.Schema
import io.swagger.v3.oas.annotations.responses.ApiResponse
import io.swagger.v3.oas.annotations.responses.ApiResponses
import io.swagger.v3.oas.annotations.security.SecurityRequirement
import io.swagger.v3.oas.annotations.tags.Tag
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException
import java.time.Clock
import java.time.Instant

@Configuration(proxyBeanMethods = false)
internal class AdminGatheringCertificationConfiguration {
    @Bean
    fun adminGatheringCertificationQuery(port: AdminGatheringCertificationPort) = AdminGatheringCertificationQuery(port)
}

@JsonInclude(JsonInclude.Include.ALWAYS)
internal data class AdminGatheringCertificationResponse(
    val gatheringId: Long,
    val title: String,
    val activityStartedAt: Instant,
    @field:Schema(description = "실제 종료 시각 또는 활동 종료 예정 시각. 종료 시각 자체는 활동 기간에서 제외한다.")
    val activityEndsAt: Instant,
    @field:Schema(description = "모임장 이름. 계정의 이름이 삭제된 경우 null", nullable = true, requiredMode = Schema.RequiredMode.REQUIRED)
    val leaderName: String?,
    @field:Schema(description = "모임장을 포함한 현재 멤버 수")
    val participantCount: Int,
    @field:Schema(description = "인증이 완료된 주차 수. 인증을 완료한 이번 주도 포함한다.")
    val completedWeekCount: Int,
    @field:Schema(description = "완료 주차 집계의 분모. 지난 주차 수에 인증이 완료된 이번 주를 더한다.")
    val countedWeekCount: Int,
    val currentWeekStatus: GatheringCertificationStatus,
    @field:Schema(description = "이번 주부터 1주차까지 최신순")
    val weeks: List<AdminGatheringCertificationWeekResponse>,
    @field:Schema(description = "참여 대상 설정. 전체 대상인 경우 null", nullable = true, requiredMode = Schema.RequiredMode.REQUIRED)
    val participationTarget: AdminGatheringParticipationTargetResponse?,
)

internal data class AdminGatheringTargetGenerationResponse(val generationId: Long, val generationNumber: Int)

internal data class AdminGatheringParticipationTargetResponse(
    val generations: List<AdminGatheringTargetGenerationResponse>,
    val memberCategories: List<AdminGatheringMemberCategory>,
)

@JsonInclude(JsonInclude.Include.ALWAYS)
internal data class AdminGatheringCertificationWeekResponse(
    @field:Schema(minimum = "1", maximum = "14")
    val week: Int,
    @field:Schema(description = "1주차는 모집 마감 시각, 이후는 한국 시간 월요일 0시")
    val startsAt: Instant,
    @field:Schema(description = "해당 주차의 배타적 종료 시각")
    val endsAt: Instant,
    val status: GatheringCertificationStatus,
    @field:Schema(description = "삭제되지 않은 글 중 가장 먼저 작성된 글. 글이 없으면 null", nullable = true, requiredMode = Schema.RequiredMode.REQUIRED)
    val post: AdminGatheringCertificationPostResponse?,
)

@JsonInclude(JsonInclude.Include.ALWAYS)
internal data class AdminGatheringCertificationPostResponse(
    val id: Long,
    @field:Schema(description = "작성자 이름. 계정의 이름이 삭제된 경우 null", nullable = true, requiredMode = Schema.RequiredMode.REQUIRED)
    val authorName: String?,
    val createdAt: Instant,
)

@RestController
@Tag(name = "Admin Gathering")
@SecurityRequirement(name = "staffBearerAuth")
internal class AdminGatheringCertificationController(
    private val query: AdminGatheringCertificationQuery,
    private val clock: Clock,
) {
    @GetMapping("/api/admin/gatherings/{gatheringId}/certification-status")
    @Operation(
        summary = "진행 중이거나 종료된 소모임의 주차별 인증 현황 조회",
        description = "COM-03·MEM-05·ADM-01. 모든 백오피스 Staff가 선택 기수와 관계없이 활동 중이거나 종료된 소모임 한 곳을 조회한다.",
    )
    @ApiResponses(
        ApiResponse(responseCode = "200", description = "조회 성공", content = [Content(schema = Schema(implementation = AdminGatheringCertificationResponse::class))]),
        ApiResponse(responseCode = "400", description = "INVALID_GATHERING_REQUEST", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
        ApiResponse(responseCode = "401", description = "STAFF_AUTHENTICATION_FAILED", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
        ApiResponse(responseCode = "404", description = "GATHERING_NOT_FOUND", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
        ApiResponse(responseCode = "409", description = "GATHERING_NOT_ACTIVE (모집 중 또는 반려)", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
        ApiResponse(responseCode = "503", description = "GATHERING_UNAVAILABLE", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
    )
    fun read(
        @Parameter(description = "소모임 ID", schema = Schema(minimum = "1"))
        @PathVariable gatheringId: Long,
    ): AdminGatheringCertificationResponse {
        if (gatheringId <= 0) throw InvalidCertificationRequestException()
        return query.read(gatheringId, clock.instant()).toResponse()
    }

    @ExceptionHandler(InvalidCertificationRequestException::class, MethodArgumentTypeMismatchException::class)
    fun invalidRequest() = error(HttpStatus.BAD_REQUEST, ApiErrorCode.INVALID_GATHERING_REQUEST, "Invalid gathering ID.")

    @ExceptionHandler(GatheringNotFoundException::class)
    fun notFound(exception: GatheringNotFoundException) =
        error(HttpStatus.NOT_FOUND, ApiErrorCode.GATHERING_NOT_FOUND, exception.message)

    @ExceptionHandler(GatheringNotActiveException::class)
    fun notActive(exception: GatheringNotActiveException) =
        error(HttpStatus.CONFLICT, ApiErrorCode.GATHERING_NOT_ACTIVE, exception.message)

    @ExceptionHandler(GatheringPersistenceException::class)
    fun unavailable(exception: GatheringPersistenceException) =
        error(HttpStatus.SERVICE_UNAVAILABLE, ApiErrorCode.GATHERING_UNAVAILABLE, exception.message)

    private fun error(status: HttpStatus, code: ApiErrorCode, message: String?) =
        ResponseEntity.status(status).body(ErrorResponse(code.name, message))
}

private class InvalidCertificationRequestException : RuntimeException()

private fun AdminGatheringCertification.toResponse() = AdminGatheringCertificationResponse(
    gatheringId, title, activityStartedAt, activityEndsAt, leaderName, participantCount,
    completedWeekCount, countedWeekCount, currentWeekStatus,
    weeks.map { week ->
        AdminGatheringCertificationWeekResponse(
            week.week, week.startsAt, week.endsAt, week.status,
            week.post?.let { AdminGatheringCertificationPostResponse(it.id, it.authorName, it.createdAt) },
        )
    },
    participationTarget?.toResponse(),
)

internal fun backend.yappplus.gathering.application.GatheringParticipationTarget.toResponse() =
    AdminGatheringParticipationTargetResponse(
        generations.map { AdminGatheringTargetGenerationResponse(it.generationId, it.generationNumber) },
        memberCategories.map { AdminGatheringMemberCategory.valueOf(it.name) },
    )
