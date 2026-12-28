package backend.yappplus.user

import backend.yappplus.auth.ApiErrorCode
import backend.yappplus.auth.ErrorResponse
import backend.yappplus.user.application.AdminGenerationQueryFailedException
import backend.yappplus.user.application.GetAdminGenerationDetail
import java.time.LocalDate
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException
import backend.yappplus.user.application.ListAdminGenerationsUseCase
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.media.Schema
import io.swagger.v3.oas.annotations.responses.ApiResponse
import io.swagger.v3.oas.annotations.responses.ApiResponses
import io.swagger.v3.oas.annotations.security.SecurityRequirement
import io.swagger.v3.oas.annotations.tags.Tag
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RestController

data class AdminGenerationListResponse(
    @field:Schema(description = "기수 번호 내림차순의 전체 기수. 없으면 빈 배열", requiredMode = Schema.RequiredMode.REQUIRED)
    val generations: List<AdminGenerationListItemResponse>,
)

data class AdminGenerationListItemResponse(
    @field:Schema(description = "다른 어드민 API에 전달할 기수 식별자", requiredMode = Schema.RequiredMode.REQUIRED)
    val generationId: Long,
    @field:Schema(description = "기수 번호", requiredMode = Schema.RequiredMode.REQUIRED)
    val generationNumber: Int,
    @field:Schema(description = "기수 표시 이름", requiredMode = Schema.RequiredMode.REQUIRED)
    val generationName: String,
)

data class AdminGenerationDetailResponse(
    val generationId: Long,
    val generationNumber: Int,
    val generationName: String,
    @field:Schema(description = "기수 활동 시작일 (KST, 포함)", type = "string", format = "date")
    val activityStartDate: LocalDate,
    @field:Schema(description = "기수 활동 종료일 (KST, 포함)", type = "string", format = "date")
    val activityEndDate: LocalDate,
    @field:Schema(description = "한국 날짜 기준 활동 중인 기수인지 여부")
    val current: Boolean,
)

@RestController
@Tag(name = "Admin Generations", description = "운영진 기수 선택")
@SecurityRequirement(name = "staffBearerAuth")
class AdminGenerationListController(
    private val listGenerations: ListAdminGenerationsUseCase,
    private val getGeneration: GetAdminGenerationDetail,
) {
    @Operation(
        summary = "관리 가능한 전체 기수 목록 조회",
        description = "STAFF는 별도 기수 소속 제한 없이 과거·현재·미래 전체 기수를 조회한다. 기수 번호·ID 내림차순이며 생성일 및 활동 여부로 제한하지 않는다. 페이지네이션 없이 반환하고, 등록된 기수가 없으면 빈 배열을 반환한다. 클라이언트는 첫 항목을 기본 기수로 선택할 수 있다.",
    )
    @ApiResponses(
        ApiResponse(responseCode = "200", description = "전체 기수 목록 조회 성공"),
        ApiResponse(responseCode = "401", description = "STAFF_AUTHENTICATION_FAILED"),
        ApiResponse(responseCode = "500", description = "GENERATION_QUERY_FAILED"),
    )
    @GetMapping("/api/admin/generations")
    fun list(): AdminGenerationListResponse = AdminGenerationListResponse(
        listGenerations.list().map { AdminGenerationListItemResponse(it.generationId.value, it.generationNumber, it.generationName) },
    )

    @Operation(summary = "기수 상세 조회", description = "선택한 기수의 활동 기간과 한국 날짜 기준 현재 활동 여부를 반환한다.")
    @ApiResponses(
        ApiResponse(responseCode = "200", description = "기수 상세 조회 성공"),
        ApiResponse(responseCode = "400", description = "INVALID_REQUEST"),
        ApiResponse(responseCode = "401", description = "STAFF_AUTHENTICATION_FAILED"),
        ApiResponse(responseCode = "404", description = "GENERATION_NOT_FOUND"),
        ApiResponse(responseCode = "500", description = "GENERATION_QUERY_FAILED"),
    )
    @GetMapping("/api/admin/generations/{generationId}")
    fun detail(@PathVariable generationId: Long): AdminGenerationDetailResponse {
        if (generationId <= 0) throw InvalidGenerationIdException()
        val detail = getGeneration.get(GenerationId(generationId)) ?: throw AdminGenerationNotFoundException()
        val generation = detail.generation
        return AdminGenerationDetailResponse(
            generationId, generation.number, generation.name,
            generation.activityStartedAt, generation.activityEndedAt, detail.current,
        )
    }

    @ExceptionHandler(InvalidGenerationIdException::class, MethodArgumentTypeMismatchException::class)
    fun invalidId() = ResponseEntity.badRequest()
        .body(ErrorResponse(ApiErrorCode.INVALID_REQUEST.name, "Generation ID must be a positive integer."))

    @ExceptionHandler(AdminGenerationNotFoundException::class)
    fun notFound() = ResponseEntity.status(HttpStatus.NOT_FOUND)
        .body(ErrorResponse(ApiErrorCode.GENERATION_NOT_FOUND.name, "Generation was not found."))

    @ExceptionHandler(AdminGenerationQueryFailedException::class)
    fun queryFailed(): ResponseEntity<ErrorResponse> = ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
        .body(ErrorResponse(ApiErrorCode.GENERATION_QUERY_FAILED.name, "Generation query failed."))
}

private class InvalidGenerationIdException : RuntimeException()
private class AdminGenerationNotFoundException : RuntimeException()
